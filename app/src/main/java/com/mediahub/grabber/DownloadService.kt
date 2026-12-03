package com.mediahub.grabber

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduler = DownloadScheduler()
    private var working = false
    private var latestStartId = 0
    @Volatile private var lastNotifAt = 0L

    companion object {
        const val CHANNEL = "downloads"
        const val NOTIF_ID = 42
        const val ACTION_ENQUEUE = "com.mediahub.grabber.ENQUEUE"
        const val ACTION_CANCEL = "com.mediahub.grabber.CANCEL"
        const val ACTION_PAUSE = "com.mediahub.grabber.PAUSE"
        const val ACTION_RESUME = "com.mediahub.grabber.RESUME"
        private const val NOTIF_THROTTLE_MS = 450L

        fun start(ctx: Context) {
            val i = Intent(ctx, DownloadService::class.java)
            runCatching { ctx.startForegroundService(i) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundCompat("Preparing…")
        JobQueue.load(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_CANCEL -> {
                val ids = intent.getStringArrayListExtra("jobIds")
                    ?: listOfNotNull(intent.getStringExtra("jobId"))
                for (id in ids) cancelJob(id)
                scheduler.wake()
                return START_STICKY
            }
            ACTION_PAUSE -> {
                val id = intent.getStringExtra("jobId")
                if (id != null) pauseJob(id)
                scheduler.wake()
                return START_STICKY
            }
            ACTION_RESUME -> {
                val id = intent.getStringExtra("jobId")
                if (id != null) resumeJob(id)
            }
        }
        scheduler.wake()
        if (!working) {
            working = true
            scope.launch { drainQueue() }
        }
        return START_STICKY
    }

    private fun pauseJob(id: String) {
        JobQueue.update(id) {
            if (it.status == JobStatus.QUEUED || it.status == JobStatus.RUNNING)
                it.copy(status = JobStatus.PAUSED, eta = "", speed = "Paused")
            else it
        }
        JobQueue.saveAsync(this)
        // Kill process WITHOUT deleting .part / .aria2 files so resume continues from exact byte.
        runCatching { YoutubeDL.getInstance().destroyProcessById("job-$id") }
    }

    private fun resumeJob(id: String) {
        JobQueue.update(id) {
            if (it.status == JobStatus.PAUSED)
                it.copy(status = JobStatus.QUEUED, speed = "", eta = "")
            else it
        }
        JobQueue.saveAsync(this)
    }

    private fun cancelJob(id: String) {
        JobQueue.update(id) {
            if (it.status == JobStatus.QUEUED || it.status == JobStatus.RUNNING || it.status == JobStatus.PAUSED)
                it.copy(status = JobStatus.CANCELED, eta = "", speed = "", finishedAt = System.currentTimeMillis())
            else it
        }
        JobQueue.saveAsync(this)
        runCatching { YoutubeDL.getInstance().destroyProcessById("job-$id") }
    }

    private fun isWifiConnected(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private suspend fun drainQueue() {
        try {
            runCatching { Ytdlp.initMedia(this) { msg -> notify("Preparing…", msg, 0, true) } }
            val parallel = Prefs.parallelDownloads(this).coerceIn(1, 10)
            Diag.add("queue", "starting $parallel parallel worker(s)")
            while (true) {
                scheduler.drain(
                    parallel = parallel,
                    claim = { JobQueue.claimNext(parallel) },
                    hasQueued = { JobQueue.queued().isNotEmpty() },
                    ready = { !Prefs.wifiOnly(this) || isWifiConnected() },
                    onWaiting = { notify("Waiting for Wi-Fi", "${JobQueue.queued().size} download(s) queued", 0, true) }
                ) { job ->
                    try { runJob(job) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) {
                        Diag.add("queue", "worker: ${Failures.headline(e)}")
                        JobQueue.update(job.id) {
                            if (it.status != JobStatus.RUNNING) it else it.copy(
                                status = JobStatus.FAILED, error = Failures.headline(e),
                                finishedAt = System.currentTimeMillis()
                            )
                        }
                    }
                }
                val done = withContext(Dispatchers.Main) {
                    if (JobQueue.queued().isNotEmpty()) false else {
                        working = false
                        JobQueue.saveAsync(this@DownloadService)
                        if (stopSelfResult(latestStartId)) stopForegroundCompat()
                        true
                    }
                }
                if (done) break
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.add("queue", "service error: ${Failures.headline(e)}")
            withContext(Dispatchers.Main) {
                working = false
                JobQueue.saveAsync(this@DownloadService)
                if (stopSelfResult(latestStartId)) stopForegroundCompat()
            }
        }
    }

    private data class DownloadAttempt(val success: Boolean, val usedAria2: Boolean, val ariaExitCode: Int? = null, val usedSnapshot: Boolean = false)

    private fun runJob(job: Job) {
        if (JobQueue.jobs.value.firstOrNull { it.id == job.id }?.status != JobStatus.RUNNING) return
        notifyActive(force = true)

        val dir = JobFiles.directory(Ytdlp.downloadDir(this), job.id)
        check(dir.exists() || dir.mkdirs()) { "Could not create download workspace" }
        val before = snapshot(dir)

        var attempt = 0
        var success = false
        var forceBuiltin = DownloadRecovery.prefersBuiltinHost(job.url)
        while (attempt < 2 && !success) {
            attempt++
            val st = JobQueue.jobs.value.firstOrNull { it.id == job.id }?.status
            if (st != JobStatus.RUNNING) return
            val result = tryDownload(job, dir, forceBuiltin, allowSnapshot = attempt == 1)
            success = result.success
            val stAfter = JobQueue.jobs.value.firstOrNull { it.id == job.id }?.status
            if (stAfter != JobStatus.RUNNING) return
            if (!success && result.usedSnapshot) {
                ExtractionSnapshots.store.invalidate(job.url)
                Diag.add("download", "fresh handoff failed; next attempt re-extracts from the original link")
            }
            if (!success && attempt == 1) {
                forceBuiltin = DownloadRecovery.shouldUseBuiltin(result.usedAria2, result.ariaExitCode) ||
                    (result.usedAria2 && result.ariaExitCode == null)
                if (forceBuiltin) {
                    DownloadRecovery.rememberBuiltinHost(job.url)
                    Diag.add("download", "aria2 code ${result.ariaExitCode}; retrying this job with built-in downloader")
                    notify("Retrying with built-in downloader", job.title, 0, true)
                } else notify("Retrying", "${job.title} — clearing partial files", 0, true)
                cleanPartials(dir)
                JobQueue.update(job.id) {
                    if (it.status == JobStatus.RUNNING) it.copy(progress = 0f, eta = "", speed = "") else it
                }
            }
        }

        if (!success) {
            JobQueue.update(job.id) {
                if (it.status != JobStatus.RUNNING) it else it.copy(
                    status = JobStatus.FAILED,
                    error = it.error ?: "download failed",
                    finishedAt = System.currentTimeMillis()
                )
            }
            notifyDone(job.title, "Download failed", false)
            return
        }

        val produced = newFiles(dir, before)
        if (produced.isEmpty()) {
            JobQueue.update(job.id) {
                if (it.status != JobStatus.RUNNING) it else it.copy(
                    status = JobStatus.FAILED,
                    error = "no output file produced",
                    finishedAt = System.currentTimeMillis()
                )
            }
            notifyDone(job.title, "No file produced", false)
            return
        }

        val tree = Prefs.treeUri(this)
        notify("Saving", produced.first().name, 100, true)
        var lastUri: String? = null
        var totalBytes = 0L
        var saved = 0
        for (f in produced) {
            if (JobQueue.jobs.value.firstOrNull { it.id == job.id }?.status != JobStatus.RUNNING) return
            val uri = if (tree.isNotEmpty()) copyToTree(tree, f) else MediaSaver.publish(this, f, job.kind)
            if (uri != null) {
                lastUri = uri.toString()
                totalBytes += f.length()
                saved++
                runCatching { f.delete() }
            }
        }
        val allSaved = saved == produced.size
        JobQueue.update(job.id) {
            if (it.status != JobStatus.RUNNING) it else it.copy(
                status = if (allSaved) JobStatus.DONE else JobStatus.FAILED,
                progress = if (allSaved) 100f else it.progress,
                mediaUri = lastUri,
                bytes = totalBytes,
                finishedAt = System.currentTimeMillis(),
                eta = "", speed = "",
                error = if (allSaved) null else "Saved $saved of ${produced.size} files; unsaved files remain in app storage",
                displayName = if (tree.isNotEmpty()) Prefs.destinationLabel(this@DownloadService) else "Gallery / MediaGrabber"
            )
        }
        if (allSaved) dir.deleteRecursively()
        notifyDone(job.title, if (allSaved) "Download saved" else "Could not save every file", allSaved)
        JobQueue.saveAsync(this)
    }

    private fun notifyActive(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifAt < NOTIF_THROTTLE_MS) return
        lastNotifAt = now

        val running = JobQueue.running()
        val avg = running.map { it.progress }.average().takeIf { !it.isNaN() }?.toInt() ?: 0
        val speed = running.mapNotNull { it.speed.ifEmpty { null } }.maxOrNull() ?: ""
        val text = when {
            running.isEmpty() -> "Preparing…"
            running.size == 1 -> running.first().title
            else -> "${running.size} files · ${avg}%"
        }
        notify(
            if (running.size > 1) "Downloading ${running.size} files" else "Downloading",
            if (speed.isNotEmpty()) "$text · $speed" else text,
            avg, true
        )
    }

    private fun tryDownload(job: Job, dir: File, forceBuiltin: Boolean, allowSnapshot: Boolean): DownloadAttempt {
        check(job.audioFormat != "mp3" || Ytdlp.ffmpegReady) {
            "MP3 conversion needs FFmpeg. Restart the app and retry after engine setup completes."
        }
        val handoff = if (allowSnapshot && !job.playlist) ExtractionSnapshots.store.get(job.url, Ytdlp.version) else null
        val req = if (handoff != null) YoutubeDLRequest(emptyList<String>()) else YoutubeDLRequest(job.url)
        val activeParallel = JobQueue.running().size.coerceIn(1, 10)
        val plan = Native.buildPlan(
            kind = job.kind,
            formatId = "",
            height = 0,
            progressive = false,
            playlist = job.playlist,
            audioFormat = job.audioFormat,
            ffmpeg = Ytdlp.ffmpegReady,
            aria2 = Ytdlp.ariaReady,
            jsRuntime = "",
            parallel = activeParallel,
            selectorOverride = job.selector,
            aria2Path = Ytdlp.aria2Path,
            concurrentDownloads = if (job.url.contains("youtu")) 1 else 0,
            limitRate = Prefs.speedLimitBps(this),
            avoidThrottling = Prefs.avoidThrottling(this)
        )
        val mode = Prefs.engineMode(this)
        val preferNative = mode == "native" || (mode == "auto" && SpeedTest.chosen(this) == SpeedTest.Engine.NATIVE)
        val args = if (forceBuiltin || preferNative)
            DownloadRecovery.builtinArgs(plan.args, (32 / activeParallel).coerceAtLeast(4))
        else plan.args
        val args2 = args.ifEmpty { job.extraArgs }
        val ca = File(noBackupFilesDir, "youtubedl-android/packages/python/usr/etc/tls/cert.pem")
        for ((k, v) in ExtractionPolicy.cachedArgs(args2, Ytdlp.extractionCacheDir(this))) {
            val normalized = if (k == "--downloader-args") Native.normalizeAriaArgs(v) else v
            val value = if (k == "--downloader-args" && normalized.startsWith("aria2c:") && ca.isFile)
                "$normalized --ca-certificate=${ca.absolutePath}" else normalized
            if (value.isEmpty()) req.addOption(k) else req.addOption(k, value)
        }
        req.addOption("-f", job.selector)
        req.addOption("--windows-filenames")
        req.addOption("-o", File(dir, outputTemplate(job)).absolutePath)
        if (plan.merge) req.addOption("--merge-output-format", "mp4")

        // FFmpeg power tools
        if (job.clipRange.isNotBlank()) {
            req.addOption("--download-sections", "*${job.clipRange.trim()}")
            req.addOption("--force-keyframes-at-cuts")
        }
        if (Prefs.embedSubs(this) && job.kind == Kind.VIDEO) {
            req.addOption("--embed-subs")
            req.addOption("--sub-langs", "all,-live_chat")
        }
        if (Prefs.embedThumbnail(this)) {
            req.addOption("--embed-thumbnail")
            req.addOption("--add-metadata")
        }
        if (Prefs.sponsorBlock(this)) {
            req.addOption("--sponsorblock-remove", "default")
        }

        val usedAria2 = args2.any { it.first == "--downloader" && it.second == Ytdlp.aria2Path && it.second.isNotEmpty() }
        val startedAt = System.currentTimeMillis()

        // Fast path: if direct stream URLs are already cached (or can be resolved natively in <500ms)
        // and no yt-dlp-only post-processing is needed, run libaria2c.so directly without booting CPython.
        val canDirect = usedAria2 && !forceBuiltin && !job.playlist &&
            job.clipRange.isBlank() &&
            !Prefs.embedSubs(this) && !Prefs.embedThumbnail(this) && !Prefs.sponsorBlock(this) &&
            (job.audioFormat != "mp3" || Ytdlp.ffmpegReady)
        if (canDirect) {
            val directAttempt = tryDirectAria2(job, dir, activeParallel, startedAt, ca)
            if (directAttempt != null) return directAttempt
        }

        Diag.add("download", "job ${job.id.take(8)} starting; engine=${if (usedAria2) "aria2" else "built-in"}")
        var infoFile: File? = null
        var lastOutputLine = ""
        return try {
            if (handoff != null) {
                val folder = File(cacheDir, "extraction-handoff").apply { mkdirs(); check(isDirectory) }
                infoFile = File.createTempFile("extract-", ".info.json", folder).apply { writeText(handoff) }
                req.addOption("--load-info-json", infoFile!!.absolutePath)
                Diag.add("download", "job ${job.id.take(8)} reusing fresh extraction; no page extraction requested")
            }
            YoutubeDL.getInstance().execute(req, "job-${job.id}") { progress, eta, line ->
                val cleanLine = line.orEmpty().trim()
                if (cleanLine.isNotEmpty()) lastOutputLine = cleanLine
                val speed = DownloadTelemetry.speed(cleanLine)
                JobQueue.updateProgress(
                    job.id,
                    progress,
                    if (eta > 0) "${eta}s" else "",
                    speed
                )
                notifyActive()
                kotlin.Unit
            }
            Diag.add("download", "job ${job.id.take(8)} completed in ${System.currentTimeMillis() - startedAt}ms")
            JobQueue.update(job.id) { if (it.status == JobStatus.RUNNING) it.copy(error = null) else it }
            DownloadAttempt(true, usedAria2, usedSnapshot = handoff != null)
        } catch (e: Exception) {
            val exitCode = DownloadRecovery.ariaExitCode(e.message) ?: DownloadRecovery.ariaExitCode(lastOutputLine)
            val rawReason = e.message?.trim().orEmpty().ifEmpty {
                lastOutputLine.ifEmpty { e.javaClass.simpleName }
            }
            val detail = DiagnosticRedaction.redact(rawReason)
                .replace('\n', ' ').take(350)
            Diag.add("download", "job ${job.id.take(8)} failed after ${System.currentTimeMillis() - startedAt}ms: $detail")
            JobQueue.update(job.id) { if (it.status == JobStatus.RUNNING) it.copy(error = detail) else it }
            DownloadAttempt(false, usedAria2, exitCode, usedSnapshot = handoff != null)
        } finally {
            infoFile?.let { file -> runCatching { file.delete() } }
        }
    }

    private fun tryDirectAria2(job: Job, dir: File, activeParallel: Int, startedAt: Long, ca: File): DownloadAttempt? {
        val firstTok = job.selector.substringBefore('+').substringBefore('/')
        val formatId = firstTok.takeIf {
            it.isNotEmpty() && (it.all(Char::isDigit) || it.startsWith("mp4-") || it.startsWith("tiktok-") ||
                it.startsWith("reddit-") || it.startsWith("og-") || it == "best-mp4")
        }.orEmpty()
        val maxHeight = Regex("""height<=(\d+)""").find(job.selector)?.groupValues?.get(1)?.toIntOrNull() ?: 0

        var candidate = com.mediahub.grabber.engine.DirectStreamCache.find(job.url, formatId, job.kind, maxHeight)
        if (candidate == null) {
            // Fast native resolution for playlist/CSV/M3U batch items without booting CPython.
            runCatching {
                kotlinx.coroutines.runBlocking {
                    if (Ytdlp.youtubeId(job.url) != null) {
                        com.mediahub.grabber.engine.NativeYouTubeExtractor.extract(job.url)
                    } else {
                        com.mediahub.grabber.engine.SocialExtractors.extract(job.url)
                    }
                }
            }
            candidate = com.mediahub.grabber.engine.DirectStreamCache.find(job.url, formatId, job.kind, maxHeight)
        }
        if (candidate == null) return null
        val audioUrl = candidate.audioUrl
        val needsMux = !candidate.progressive && !audioUrl.isNullOrBlank()
        if (needsMux && !Ytdlp.ffmpegReady) return null

        Diag.add("download", "job ${job.id.take(8)} starting; engine=direct-aria2")
        val conns = (16 / activeParallel.coerceIn(1, 10)).coerceIn(2, 16)
        val safeBase = sanitizeFilename(job.title).ifBlank { "media_${job.id.take(8)}" }

        return try {
            val part1Name = if (needsMux) ".part_v.${candidate.ext}" else "$safeBase.${candidate.ext}"
            val ok1 = runAria2Process(job, dir, candidate.videoUrl, part1Name, candidate.headers, conns, ca)
            if (!ok1) {
                Diag.add("download", "job ${job.id.take(8)} direct-aria2 failed; falling back to yt-dlp")
                cleanPartials(dir)
                return null
            }
            if (needsMux && audioUrl != null) {
                val part2Name = ".part_a.m4a"
                val ok2 = runAria2Process(job, dir, audioUrl, part2Name, candidate.headers, conns, ca)
                if (!ok2) {
                    Diag.add("download", "job ${job.id.take(8)} direct-aria2 audio failed; falling back to yt-dlp")
                    cleanPartials(dir)
                    return null
                }
                val vFile = File(dir, part1Name)
                val aFile = File(dir, part2Name)
                val outFile = File(dir, "$safeBase.mp4")
                val muxOk = runFfmpegProcess(listOf("-y", "-i", vFile.absolutePath, "-i", aFile.absolutePath, "-c", "copy", outFile.absolutePath))
                runCatching { vFile.delete() }
                runCatching { aFile.delete() }
                if (!muxOk || !outFile.exists()) {
                    Diag.add("download", "job ${job.id.take(8)} direct-ffmpeg mux failed; falling back to yt-dlp")
                    cleanPartials(dir)
                    return null
                }
            } else if (job.kind == Kind.AUDIO && job.audioFormat == "mp3" && candidate.ext != "mp3") {
                val rawAudio = File(dir, part1Name)
                val mp3File = File(dir, "$safeBase.mp3")
                val mp3Ok = runFfmpegProcess(listOf("-y", "-i", rawAudio.absolutePath, "-vn", "-c:a", "libmp3lame", "-q:a", "2", mp3File.absolutePath))
                runCatching { rawAudio.delete() }
                if (!mp3Ok || !mp3File.exists()) {
                    Diag.add("download", "job ${job.id.take(8)} direct-ffmpeg mp3 failed; falling back to yt-dlp")
                    cleanPartials(dir)
                    return null
                }
            }

            Diag.add("download", "job ${job.id.take(8)} completed in ${System.currentTimeMillis() - startedAt}ms (direct-aria2)")
            JobQueue.update(job.id) { if (it.status == JobStatus.RUNNING) it.copy(error = null) else it }
            DownloadAttempt(true, usedAria2 = true, usedSnapshot = true)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.add("download", "job ${job.id.take(8)} direct-aria2 error: ${e.message}; falling back to yt-dlp")
            cleanPartials(dir)
            null
        }
    }

    private fun runAria2Process(
        job: Job,
        dir: File,
        url: String,
        outName: String,
        headers: Map<String, String>,
        conns: Int,
        ca: File
    ): Boolean {
        val cmd = mutableListOf(
            Ytdlp.aria2Path,
            "--dir=${dir.absolutePath}",
            "--out=$outName",
            "-x", conns.toString(),
            "-s", conns.toString(),
            "-k", "1M",
            "--min-split-size=1M",
            "--stream-piece-selector=geom",
            "--optimize-concurrent-downloads=true",
            "--continue=true",
            "--max-tries=5",
            "--retry-wait=2",
            "--connect-timeout=15",
            "--timeout=20",
            "--async-dns=false",
            "--allow-overwrite=true",
            "--auto-file-renaming=false",
            "--summary-interval=1"
        )
        if (ca.isFile) cmd += "--ca-certificate=${ca.absolutePath}"
        for ((k, v) in headers) {
            cmd += "--header=$k: $v"
        }
        val limit = Prefs.speedLimitBps(this)
        if (limit > 0) cmd += "--max-download-limit=$limit"
        cmd += url

        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val pctRe = Regex("""\((\d{1,3})%\)""")
        val dlRe = Regex("""DL:([^\s\]]+)""")
        val etaRe = Regex("""ETA:([^\s\]]+)""")
        proc.inputStream.bufferedReader().use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                if (JobQueue.jobs.value.firstOrNull { it.id == job.id }?.status != JobStatus.RUNNING) {
                    proc.destroyForcibly()
                    return false
                }
                val l = line.orEmpty()
                val pct = pctRe.find(l)?.groupValues?.get(1)?.toFloatOrNull()
                if (pct != null) {
                    val speed = dlRe.find(l)?.groupValues?.get(1).orEmpty()
                    val eta = etaRe.find(l)?.groupValues?.get(1).orEmpty()
                    JobQueue.updateProgress(job.id, pct, eta, speed)
                    notifyActive()
                }
            }
        }
        return proc.waitFor() == 0
    }

    private fun runFfmpegProcess(args: List<String>): Boolean {
        if (Ytdlp.ffmpegPath.isEmpty()) return false
        val proc = ProcessBuilder(listOf(Ytdlp.ffmpegPath) + args).redirectErrorStream(true).start()
        proc.inputStream.bufferedReader().use { it.readText() }
        return proc.waitFor() == 0
    }

    private fun sanitizeFilename(raw: String): String =
        raw.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_").trim().take(100)

    private fun copyToTree(treeUri: String, file: File): android.net.Uri? {
        val root = runCatching {
            android.provider.DocumentsContract.buildDocumentUriUsingTree(
                android.net.Uri.parse(treeUri),
                android.provider.DocumentsContract.getTreeDocumentId(android.net.Uri.parse(treeUri))
            )
        }.getOrNull() ?: return null
        val mime = MediaSaver.guessMime(file) ?: "application/octet-stream"
        val doc = runCatching {
            android.provider.DocumentsContract.createDocument(contentResolver, root, mime, file.name)
        }.getOrNull() ?: return null
        val wrote = runCatching {
            val out = contentResolver.openOutputStream(doc) ?: error("Unable to open destination")
            out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
        }.isSuccess
        if (!wrote) {
            runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, doc) }
            return null
        }
        return doc
    }

    private fun outputTemplate(job: Job): String = when {
        job.playlist -> "%(playlist_title,playlist_id|Collection)s/%(playlist_index)02d - %(title).120B.%(ext)s"
        job.playlistIndex > 0 -> "${"%02d".format(job.playlistIndex)} - %(title).120B.%(ext)s"
        else -> "%(title).120B.%(ext)s"
    }

    private fun snapshot(dir: File): Map<String, Long> =
        dir.walkTopDown().filter { it.isFile }.associate { it.absolutePath to it.lastModified() }

    private fun newFiles(dir: File, before: Map<String, Long>): List<File> {
        val fresh = dir.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && !it.name.endsWith(".aria2") }
            .filter { before[it.absolutePath] != it.lastModified() || before[it.absolutePath] == null }
            .sortedBy { it.absolutePath }
            .toList()
        if (fresh.isNotEmpty()) return fresh
        return dir.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && !it.name.endsWith(".aria2") }
            .maxByOrNull { it.lastModified() }
            ?.let { listOf(it) } ?: emptyList()
    }

    private fun cleanPartials(dir: File) {
        runCatching {
            dir.walkTopDown().forEach { f ->
                if (f.isFile && (f.name.endsWith(".part") || f.name.endsWith(".ytdl") || f.name.endsWith(".aria2"))) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    private fun createChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (mgr.getNotificationChannel(CHANNEL) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows download progress"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun buildNotification(title: String, text: String, pct: Int, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (ongoing) {
            b.setProgress(100, pct.coerceIn(0, 100), pct <= 0)
            val ids = JobQueue.running().map { it.id }
            if (ids.isNotEmpty()) {
                val cancel = PendingIntent.getService(
                    this, 1,
                    Intent(this, DownloadService::class.java).apply {
                        action = ACTION_CANCEL
                        putStringArrayListExtra("jobIds", ArrayList(ids))
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                b.addAction(0, if (ids.size > 1) "Cancel all" else "Cancel", cancel)
            }
        }
        return b.build()
    }

    private fun notify(title: String, text: String, pct: Int, ongoing: Boolean) {
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIF_ID, buildNotification(title, text, pct, ongoing))
        }
    }

    private fun notifyDone(title: String, text: String, ok: Boolean) {
        runCatching {
            val n = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_download)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 1, n)
        }
    }

    private fun startForegroundCompat(text: String) {
        val n = buildNotification("Media Grabber", text, 0, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        stopForegroundCompat()
        scope.cancel()
        super.onDestroy()
    }
}
