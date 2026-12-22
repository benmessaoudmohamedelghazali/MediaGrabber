package com.mediahub.grabber

import com.mediahub.grabber.data.downloads.DownloadRepositories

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
import com.mediahub.grabber.engine.coordinator.DownloadCoordinator
import com.mediahub.grabber.engine.coordinator.ProcessGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduler = DownloadScheduler()
    private val directProcesses = DirectProcesses()

    /**
     * Direct libffmpeg.so / libaria2c.so invocations bypass YoutubeDL's wrapper, which normally
     * supplies LD_LIBRARY_PATH (where libav*.so.61 and libcares.so live) and SSL_CERT_FILE.
     */
    private fun directProcessEnvironment(): Map<String, String> {
        val pkgs = File(File(noBackupFilesDir, "youtubedl-android"), "packages")
        val libPaths = listOf("python/usr/lib", "ffmpeg/usr/lib", "aria2c/usr/lib")
            .map { File(pkgs, it).absolutePath } + applicationInfo.nativeLibraryDir
        val inheritedLd = System.getenv("LD_LIBRARY_PATH").orEmpty().takeIf { it.isNotBlank() }
        val ld = (libPaths + listOfNotNull(inheritedLd)).joinToString(":")
        val env = linkedMapOf<String, String>("LD_LIBRARY_PATH" to ld, "TMPDIR" to cacheDir.absolutePath)
        val cert = File(pkgs, "python/usr/etc/tls/cert.pem")
        if (cert.isFile) env["SSL_CERT_FILE"] = cert.absolutePath
        return env
    }
    
    // PR 4: Process gateway and coordinator
    private val processGateway = ProcessGateway()
    private val coordinator by lazy { DownloadCoordinator(processGateway, this) }
    
    private val activeProcessIds = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val jobLocks = Array(64) { Any() }
    private fun active(job: Job): Boolean = scope.isActive && !directProcesses.isStopped(job.id) &&
        DownloadRepositories.queue.jobs.value.firstOrNull { it.id == job.id }?.status == JobStatus.RUNNING
    private fun stage(job: Job, label: Int) {
        if (!active(job)) return
        DownloadRepositories.queue.update(job.id) { if (it.status == JobStatus.RUNNING) it.copy(speed = getString(label), eta = "") else it }
        notifyActive(force = true)
    }
    private fun elapsed(start: Long) = (System.nanoTime() - start) / 1_000_000

    private var working = false
    private var latestStartId = 0
    @Volatile private var lastNotifAt = 0L

    companion object {
        const val CHANNEL = "downloads"
        const val NOTIF_ID = 42
        const val ACTION_ENQUEUE = "com.mediahub.grabber.ENQUEUE"
        const val ACTION_CANCEL = "com.mediahub.grabber.CANCEL"
        const val ACTION_PAUSE = "com.mediahub.grabber.PAUSE"
        const val ACTION_RETRY = "com.mediahub.grabber.RETRY"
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
        directProcesses.environment = directProcessEnvironment()
        createChannel()
        startForegroundCompat("Preparing…")
        DownloadRepositories.queue.load(this)
        // PR 4: Rehydrate stale jobs on service start
        runCatching { coordinator.rehydrate() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_CANCEL -> {
                val ids = intent.getStringArrayListExtra("jobIds")
                    ?: listOfNotNull(intent.getStringExtra("jobId"))
                for (id in ids) cancelJob(id)
            }
            ACTION_PAUSE -> {
                val ids = intent.getStringArrayListExtra("jobIds") ?: listOfNotNull(intent.getStringExtra("jobId"))
                ids.forEach { pauseJob(it) }
            }
            ACTION_RESUME -> {
                val ids = intent.getStringArrayListExtra("jobIds") ?: listOfNotNull(intent.getStringExtra("jobId"))
                ids.forEach { resumeJob(it) }
            }
            ACTION_RETRY -> {
                val ids = intent.getStringArrayListExtra("jobIds") ?: listOfNotNull(intent.getStringExtra("jobId"))
                // PR 4: Delegate to coordinator
                coordinator.retry(ids.toSet())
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
        if (DownloadRepositories.queue.jobs.value.none { it.id == id && QueueActions.eligible(it, QueueAction.PAUSE) }) return
        // PR 4: Delegate to coordinator
        coordinator.pause(id)
        DownloadRepositories.queue.saveAsync(this)
        directProcesses.stop(id)
    }

    private fun resumeJob(id: String) {
        // PR 4: Delegate to coordinator
        coordinator.resume(id)
        DownloadRepositories.queue.saveAsync(this)
    }

    private fun cancelJob(id: String) {
        if (DownloadRepositories.queue.jobs.value.none { it.id == id && QueueActions.eligible(it, QueueAction.CANCEL) }) return
        // PR 4: Delegate to coordinator
        coordinator.cancel(id)
        DownloadRepositories.queue.saveAsync(this)
        directProcesses.stop(id)
    }

    /**
     * PR 1: Strict Wi-Fi/Ethernet check.
     * "Wi-Fi only" now means Wi-Fi or Ethernet only — not arbitrary unmetered mobile.
     * If unmetered mobile should be accepted, rename the preference to "Unmetered networks only."
     */
    private fun isWifiConnected(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private suspend fun drainQueue() {
        try {
            coordinator.beginDrain()
            val parallel = Prefs.parallelDownloads(this).coerceIn(1, 10)
            Diag.add("queue", "starting $parallel parallel worker(s)")
            while (true) {
                scheduler.drain(
                    parallel = parallel,
                    claim = { DownloadRepositories.queue.claimNext(parallel) },
                    hasQueued = { DownloadRepositories.queue.queued().isNotEmpty() },
                    ready = { !Prefs.wifiOnly(this) || isWifiConnected() },
                    onWaiting = { notify("Waiting for Wi-Fi", "${DownloadRepositories.queue.queued().size} download(s) queued", 0, true) }
                ) { job ->
                    try { runJob(job) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) {
                        Diag.add("queue", "worker: ${Failures.headline(e)}")
                        DownloadRepositories.queue.update(job.id) {
                            if (it.status != JobStatus.RUNNING) it else it.copy(
                                status = JobStatus.FAILED, error = Failures.headline(e),
                                finishedAt = System.currentTimeMillis()
                            )
                        }
                        DownloadRepositories.queue.saveAsync(this@DownloadService)
                    }
                }
                val done = withContext(Dispatchers.Main) {
                    if (DownloadRepositories.queue.queued().isNotEmpty()) false else {
                        working = false
                        DownloadRepositories.queue.saveAsync(this@DownloadService)
                        if (stopSelfResult(latestStartId)) stopForegroundCompat()
                        true
                    }
                }
                if (done) break
            }
            coordinator.endDrain()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.add("queue", "service error: ${Failures.headline(e)}")
            coordinator.endDrain()
            withContext(Dispatchers.Main) {
                working = false
                DownloadRepositories.queue.saveAsync(this@DownloadService)
                if (stopSelfResult(latestStartId)) stopForegroundCompat()
            }
        }
    }

    private data class DownloadAttempt(
        val success: Boolean,
        val usedAria2: Boolean,
        val ariaExitCode: Int? = null,
        val usedSnapshot: Boolean = false,
        val retryable: Boolean = true,
        val formatUnavailable: Boolean = false
    )

    private fun runJob(job: Job) = synchronized(jobLocks[(job.id.hashCode() and Int.MAX_VALUE) % jobLocks.size]) {
        directProcesses.begin(job.id)
        val totalStart = System.nanoTime()
        try {
            runJobBody(job)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            // Covers setup/FFmpeg/Error throws before tryDownload's try block: never leave a job stuck RUNNING.
            val reason = DiagnosticRedaction.redact(t.message.orEmpty())
                .replace('\n', ' ').take(300).ifBlank { Failures.headline(t) }
            Diag.add("queue", "job ${job.id.take(8)} failed (${t.javaClass.simpleName}): $reason")
            if (active(job)) {
                DownloadRepositories.queue.update(job.id) {
                    if (it.status != JobStatus.RUNNING) it else it.copy(
                        status = JobStatus.FAILED,
                        error = reason,
                        finishedAt = System.currentTimeMillis(),
                        eta = "", speed = ""
                    )
                }
                DownloadRepositories.queue.saveAsync(this)
                runCatching { notifyDone(job.title, "Download failed", false) }
            }
        } finally {
            Diag.add("timing", "job ${job.id.take(8)} total=${elapsed(totalStart)}ms")
            directProcesses.finish(job.id)
        }
    }

    private fun runJobBody(job: Job) {
        if (!active(job)) return
        if (job.savePending) {
            val dir = JobFiles.directory(Ytdlp.downloadDir(this), job.id)
            val produced = if (dir.exists()) dir.walkTopDown().filter {
                JobFiles.publishable(dir, it, job.kind) && (job.pendingOutputs.isEmpty() || it.relativeTo(dir).invariantSeparatorsPath in job.pendingOutputs)
            }.toList() else emptyList()
            publishOutputs(job, dir, produced)
            return
        }
        if (job.kind != Kind.IMAGE) runCatching { Ytdlp.initMedia(this) { msg -> notify("Preparing…", msg, 0, true) } }
        if (!active(job)) return
        stage(job, R.string.stage_finding)
        notifyActive(force = true)

        val dir = JobFiles.directory(Ytdlp.downloadDir(this), job.id)
        check(dir.exists() || dir.mkdirs()) { "Could not create download workspace" }
        val before = snapshot(dir)

        var attempt = 0
        var success = false
        var forceBuiltin = DownloadRecovery.prefersBuiltinHost(job.url)
        var useCompatibleFormatFallback = false
        while (attempt < 3 && !success) {
            attempt++
            val st = DownloadRepositories.queue.jobs.value.firstOrNull { it.id == job.id }?.status
            if (st != JobStatus.RUNNING || !active(job)) return
            val result = if (job.kind == Kind.IMAGE) {
                val ok = try {
                    var lastProgress = 0L
                    PhotoTransfer.download(job, dir, { active(job) }) { pct ->
                        val now = System.nanoTime()
                        if (now - lastProgress >= 250_000_000L || pct >= 100f) {
                            lastProgress = now
                            DownloadRepositories.queue.updateProgress(job.id, pct, "", "")
                            notifyActive()
                        }
                    }
                } catch (e: Exception) {
                    DownloadRepositories.queue.update(job.id) { if (it.status == JobStatus.RUNNING) it.copy(error = e.message?.take(240) ?: "Photo download failed") else it }
                    false
                }
                DownloadAttempt(success = ok, usedAria2 = false, ariaExitCode = null, retryable = false)
            } else tryDownload(
                job, dir, forceBuiltin,
                allowSnapshot = attempt == 1,
                useCompatibleFormatFallback = useCompatibleFormatFallback
            )
            success = result.success
            val stAfter = DownloadRepositories.queue.jobs.value.firstOrNull { it.id == job.id }?.status
            if (stAfter != JobStatus.RUNNING || !active(job)) return
            if (!success && !result.retryable) break

            if (!success && result.usedSnapshot) {
                ExtractionSnapshots.store.invalidate(job.url)
                Diag.add("download", "fresh handoff failed; next attempt re-extracts from the original link")
            }

            // A stale itag cannot be repaired by changing aria2 to yt-dlp's built-in
            // downloader. Retry once with a selector based on the requested quality.
            if (!success && result.formatUnavailable && !useCompatibleFormatFallback) {
                useCompatibleFormatFallback = true
                forceBuiltin = true
                Diag.add("download", "requested format unavailable; retrying with a compatible quality selector")
                notify("Choosing a compatible quality", job.title, 0, true)
                cleanPartials(dir)
                DownloadRepositories.queue.update(job.id) {
                    if (it.status == JobStatus.RUNNING) it.copy(progress = 0f, eta = "", speed = "") else it
                }
                continue
            }

            // Keep the existing transport recovery for non-format aria2 failures.
            if (!success && attempt < 3 && result.usedAria2 && !forceBuiltin) {
                forceBuiltin = true
                DownloadRecovery.rememberBuiltinHost(job.url)
                Diag.add("download", "aria2 code ${result.ariaExitCode}; retrying this job with built-in downloader")
                notify("Retrying with built-in downloader", job.title, 0, true)
                cleanPartials(dir)
                DownloadRepositories.queue.update(job.id) {
                    if (it.status == JobStatus.RUNNING) it.copy(progress = 0f, eta = "", speed = "") else it
                }
                continue
            }

            break
        }

        if (!success) {
            DownloadRepositories.queue.update(job.id) {
                if (it.status != JobStatus.RUNNING) it else it.copy(
                    status = JobStatus.FAILED,
                    error = it.error ?: "download failed",
                    finishedAt = System.currentTimeMillis()
                )
            }
            notifyDone(job.title, "Download failed", false)
            DownloadRepositories.queue.saveAsync(this)
            return
        }

        val produced = finalizeOutputs(job, dir, newFiles(dir, before, job.kind))
        if (!active(job)) return
        if (produced.isEmpty()) {
            DownloadRepositories.queue.update(job.id) {
                if (it.status != JobStatus.RUNNING) it else it.copy(
                    status = JobStatus.FAILED,
                    error = "no output file produced",
                    finishedAt = System.currentTimeMillis()
                )
            }
            notifyDone(job.title, "No file produced", false)
            DownloadRepositories.queue.saveAsync(this)
            return
        }

        // Durable checkpoint: retries after save failure/process death only publish staging.
        DownloadRepositories.queue.update(job.id) { it.copy(savePending = true, pendingOutputs = produced.map { f -> f.relativeTo(dir).invariantSeparatorsPath }) }
        publishOutputs(job, dir, produced)
    }

    private fun publishOutputs(job: Job, dir: File, produced: List<File>) {
        MediaCatalog.load(this)
        val previous = MediaCatalog.items.value.filter { it.jobId == job.id }
        val checkpoint = DownloadRepositories.queue.jobs.value.firstOrNull { it.id == job.id }?.pendingOutputs.orEmpty()
        val present = produced.map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
        val missing = checkpoint.any { path -> path !in present && !PublicationRecovery.published(previous, path) }
        val tree = Prefs.treeUri(this)
        stage(job, R.string.stage_saving)
        val saveStarted = System.nanoTime()
        notify(getString(R.string.stage_saving), produced.firstOrNull()?.name ?: job.title, 100, true)
        var lastUri: String? = previous.lastOrNull()?.uri ?: job.mediaUri
        var totalBytes = previous.sumOf { it.bytes }.coerceAtLeast(job.bytes)
        var saved = 0
        for (f in produced) {
            if (!active(job)) return
            val path = f.relativeTo(dir).invariantSeparatorsPath
            if (PublicationRecovery.published(previous, path)) { saved++; continue }
            val uri = if (tree.isNotEmpty()) copyToTree(tree, f) else MediaSaver.publish(this, f, job.kind)
            if (uri != null) {
                lastUri = uri.toString()
                totalBytes += f.length()
                saved++
                // Persist EVERY output independently of history retention before removing staging.
                MediaCatalog.record(this, job, uri.toString(), f.name, f.length(), MediaSaver.guessMime(f, job.kind), path)
                runCatching { f.delete() }
            }
        }
        Diag.add("timing", "job ${job.id.take(8)} saving=${elapsed(saveStarted)}ms")
        val allSaved = !missing && saved == produced.size && (produced.isNotEmpty() || previous.isNotEmpty())
        DownloadRepositories.queue.update(job.id) {
            if (it.status != JobStatus.RUNNING) it else it.copy(
                status = if (allSaved) JobStatus.DONE else JobStatus.FAILED,
                savePending = !allSaved,
                pendingOutputs = if (allSaved) emptyList() else it.pendingOutputs,
                progress = if (allSaved) 100f else it.progress,
                mediaUri = lastUri,
                bytes = totalBytes,
                finishedAt = System.currentTimeMillis(),
                eta = "", speed = "",
                error = if (allSaved) null else if (missing) "Staged output is missing; saved files were kept. Restore app storage before retrying." else "Saved $saved of ${produced.size} files; unsaved files remain in app storage",
                displayName = if (tree.isNotEmpty()) Prefs.destinationLabel(this@DownloadService) else "Gallery / MediaGrabber"
            )
        }
        if (allSaved) dir.deleteRecursively()
        notifyDone(job.title, if (allSaved) "Download saved" else "Could not save every file", allSaved)
        DownloadRepositories.queue.saveAsync(this)
    }

    private fun notifyActive(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifAt < NOTIF_THROTTLE_MS) return
        lastNotifAt = now

        val running = DownloadRepositories.queue.running()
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

    private fun tryDownload(
        job: Job,
        dir: File,
        forceBuiltin: Boolean,
        allowSnapshot: Boolean,
        useCompatibleFormatFallback: Boolean = false
    ): DownloadAttempt {
        check(job.audioFormat != "mp3" || Ytdlp.ffmpegReady) {
            "MP3 conversion needs FFmpeg. Restart the app and retry after engine setup completes."
        }
        val handoff = if (allowSnapshot && !job.playlist) ExtractionSnapshots.store.get(job.url, Ytdlp.version) else null
        val req = if (handoff != null) YoutubeDLRequest(emptyList<String>()) else YoutubeDLRequest(job.url)
        val activeParallel = DownloadRepositories.queue.running().size.coerceIn(1, 10)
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
        val isYouTube = ExtractionPolicy.isYouTubeUrl(job.url)
        val decision = com.mediahub.grabber.engine.SmartEngineSelector.decide(
            this, job, forceBuiltin, activeParallel,
            hasDirectCandidate = !job.playlist &&
                com.mediahub.grabber.engine.DirectStreamCache.select(job.url, job.selector, job.kind) != null
        )
        com.mediahub.grabber.engine.SmartEngineSelector.log(job, decision)
        val args = if (decision.strategy == com.mediahub.grabber.engine.SmartEngineSelector.Strategy.BUILTIN)
            DownloadRecovery.builtinArgs(plan.args, decision.connections)
        else plan.args
        val args2 = args.ifEmpty { job.extraArgs }
        val ca = File(noBackupFilesDir, "youtubedl-android/packages/python/usr/etc/tls/cert.pem")
        val cleanedArgs = ExtractionPolicy.cleanDownloadArgs(
            ExtractionPolicy.cachedArgs(args2, Ytdlp.extractionCacheDir(this)), isYouTube
        )
        for ((k, v) in cleanedArgs) {
            val normalized = if (k == "--downloader-args") Native.normalizeAriaArgs(v) else v
            val value = if (k == "--downloader-args" && normalized.startsWith("aria2c:") && ca.isFile)
                "$normalized --ca-certificate=${ca.absolutePath}" else normalized
            if (value.isEmpty()) req.addOption(k) else req.addOption(k, value)
        }
        if (isYouTube) {
            req.addOption("--extractor-args", ExtractionPolicy.YOUTUBE_EXTRACTOR_ARGS)
            val qjs = Ytdlp.quickJsRuntimePath(this)
            if (qjs.isNotEmpty()) req.addOption("--js-runtimes", "quickjs:$qjs")
        }
        val formatSelector = if (isYouTube) ExtractionPolicy.formatSelector(
            job.kind, job.selector, job.qualityLabel, useCompatibleFormatFallback
        ) else if (useCompatibleFormatFallback) DownloadFormatSelector.compatibleFallback(job)
        else DownloadFormatSelector.forYtDlp(job)
        req.addOption("-f", formatSelector)
        for ((key, value) in AttemptPolicy.outputArgs(job.kind, job.audioFormat)) {
            if (value.isEmpty()) req.addOption(key) else req.addOption(key, value)
        }
        // Artwork is optional and happens locally AFTER successful media conversion.
        req.addOption("--no-embed-thumbnail")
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
            req.addOption("--write-thumbnail")
            req.addOption("--add-metadata")
        }
        if (Prefs.sponsorBlock(this)) {
            req.addOption("--sponsorblock-remove", "default")
        }

        val usedAria2 = args2.any { it.first == "--downloader" && it.second == Ytdlp.aria2Path && it.second.isNotEmpty() }
        val startedAt = System.currentTimeMillis()

        // Fast path: if direct stream URLs are already cached (or can be resolved natively in <500ms)
        // and no yt-dlp-only post-processing is needed, run libaria2c.so directly without booting CPython.
        val canDirect = usedAria2 && !forceBuiltin && !useCompatibleFormatFallback && !job.playlist &&
            job.kind != Kind.IMAGE && job.clipRange.isBlank() &&
            !Prefs.embedSubs(this) && !Prefs.embedThumbnail(this) && !Prefs.sponsorBlock(this) &&
            (job.audioFormat != "mp3" || Ytdlp.ffmpegReady)
        if (canDirect) {
            val directAttempt = tryDirectAria2(job, dir, activeParallel, startedAt, ca)
            if (directAttempt != null) return directAttempt
        }

        if (!active(job)) return DownloadAttempt(false, usedAria2)
        stage(job, R.string.stage_finding)
        val fallbackAt = System.nanoTime()
        var firstFallbackProgress = false
        Diag.add("download", "job ${job.id.take(8)} starting; engine=${if (usedAria2) "aria2" else "built-in"}")
        var infoFile: File? = null
        var lastOutputLine = ""
        var lastErrorLine = ""
        return try {
            if (handoff != null) {
                val folder = File(cacheDir, "extraction-handoff").apply { mkdirs(); check(isDirectory) }
                infoFile = File.createTempFile("extract-", ".info.json", folder).apply { writeText(handoff) }
                req.addOption("--load-info-json", infoFile!!.absolutePath)
                Diag.add("download", "job ${job.id.take(8)} reusing fresh extraction; no page extraction requested")
            }
            val processId = "job-${job.id}-${java.util.UUID.randomUUID()}"
            activeProcessIds[job.id] = processId
            EngineProcessGuard.run(processId, { active(job) }, { YoutubeDL.getInstance().destroyProcessById(it) }) {
            YoutubeDL.getInstance().execute(req, processId) { progress, eta, line ->
                if (!firstFallbackProgress && progress > 0) {
                    firstFallbackProgress = true
                    Diag.add("timing", "job ${job.id.take(8)} fallback-first-progress=${elapsed(fallbackAt)}ms")
                }
                val cleanLine = line.orEmpty().trim()
                if (cleanLine.isNotEmpty()) lastOutputLine = cleanLine
                if ("ERROR:" in cleanLine) lastErrorLine = cleanLine
                val speed = when {
                    cleanLine.startsWith("[Merger]") || cleanLine.startsWith("[ExtractAudio]") -> getString(R.string.stage_converting)
                    progress > 0 -> getString(R.string.stage_downloading) + " · " + DownloadTelemetry.speed(cleanLine)
                    else -> getString(R.string.stage_connecting)
                }
                DownloadRepositories.queue.updateProgress(
                    job.id,
                    progress,
                    if (eta > 0) "${eta}s" else "",
                    speed
                )
                notifyActive()
                kotlin.Unit
            }
            }
            if (!active(job)) return DownloadAttempt(false, usedAria2, retryable = false)
            Diag.add("download", "job ${job.id.take(8)} completed in ${System.currentTimeMillis() - startedAt}ms")
            DownloadRepositories.queue.update(job.id) { if (it.status == JobStatus.RUNNING) it.copy(error = null) else it }
            DownloadAttempt(true, usedAria2, usedSnapshot = handoff != null)
        } catch (e: Exception) {
            if (!active(job)) {
                Diag.add("download", "job ${job.id.take(8)} stopped for ${DownloadRepositories.queue.jobs.value.firstOrNull { it.id == job.id }?.status}; partials preserved")
                return DownloadAttempt(false, usedAria2, retryable = false)
            }
            val exitCode = DownloadRecovery.ariaExitCode(e.message) ?: DownloadRecovery.ariaExitCode(lastOutputLine)
            val rawReason = lastErrorLine.ifEmpty {
                e.message?.trim().orEmpty().ifEmpty { lastOutputLine.ifEmpty { e.javaClass.simpleName } }
            }
            var detail = DiagnosticRedaction.redact(rawReason)
                .replace('\n', ' ').take(350)
            // Provide helpful message for Instagram photo-only posts
            val isInstagram = job.url.contains("instagram.com", ignoreCase = true)
            if (isInstagram && detail.contains("No video formats found", ignoreCase = true)) {
                detail = "This Instagram post contains only photos and requires login to access. Only public photo posts can be downloaded."
            }
            Diag.add("download", "job ${job.id.take(8)} failed after ${System.currentTimeMillis() - startedAt}ms: $detail")
            DownloadRepositories.queue.update(job.id) { if (it.status == JobStatus.RUNNING) it.copy(error = detail) else it }
            val formatUnavailable = AttemptPolicy.formatUnavailable(rawReason)
            DownloadAttempt(
                success = false,
                usedAria2 = usedAria2,
                ariaExitCode = exitCode,
                usedSnapshot = handoff != null,
                retryable = !AttemptPolicy.stopped(e) && !AttemptPolicy.postProcessing(rawReason),
                formatUnavailable = formatUnavailable
            )
        } finally {
            Diag.add("timing", "job ${job.id.take(8)} yt-dlp-attempt=${elapsed(fallbackAt)}ms")
            infoFile?.let { file -> runCatching { file.delete() } }
        }
    }

    private fun tryDirectAria2(job: Job, dir: File, activeParallel: Int, startedAt: Long, ca: File): DownloadAttempt? {
        if (!active(job)) return DownloadAttempt(false, true)
        val cache = com.mediahub.grabber.engine.DirectStreamCache
        var candidate = cache.select(job.url, job.selector, job.kind)
        if (candidate == null) {
            stage(job, R.string.stage_finding)
            val lookupAt = System.nanoTime()
            runCatching {
                if (Ytdlp.youtubeId(job.url) != null)
                    Ytdlp.resolveYouTubeDirectNow(this, job.url, 6_000L) { !active(job) }
                else kotlinx.coroutines.runBlocking {
                    com.mediahub.grabber.engine.SocialExtractors.extract(job.url, 5_000) { !active(job) }
                }
            }
            Diag.add("timing", "job ${job.id.take(8)} native-lookup=${elapsed(lookupAt)}ms")
            if (!active(job)) return DownloadAttempt(false, true)
            candidate = cache.select(job.url, job.selector, job.kind)
        }
        val selected = candidate ?: return null
        val needsMux = !selected.progressive && selected.audioUrl != null
        if (needsMux && (!Ytdlp.ffmpegReady || selected.ext != "mp4" || selected.audioExt != "m4a")) return null
        val work = File(dir, ".direct").apply { mkdirs() }
        // Resume identity excludes expiring signed query params on YouTube so refreshed URLs resume partials.
        val identityBase = if (ExtractionPolicy.isYouTubeUrl(job.url)) {
            "yt|" + com.mediahub.grabber.engine.YouTubeFastResolver.stableIdentity(
                Ytdlp.youtubeId(job.url).orEmpty(),
                "${selected.formatId}:${selected.height}:${selected.ext}:${selected.progressive}",
                if (needsMux) selected.audioFormatId else null
            )
        } else {
            "${job.selector}|${job.audioFormat}|${selected.videoUrl}|${selected.audioUrl}"
        }
        val identity = java.security.MessageDigest.getInstance("SHA-256").digest(
            identityBase.toByteArray()
        ).joinToString("") { "%02x".format(it) }
        val marker = File(work, ".identity")
        if (!marker.isFile || marker.readText() != identity) {
            work.deleteRecursively(); work.mkdirs(); marker.writeText(identity)
        }
        val conns = (16 / activeParallel.coerceIn(1, 10)).coerceIn(2, 16)
        fun download(url: String, name: String): File? {
            val file = File(work, name)
            val complete = File(work, "$name.done")
            if (complete.isFile && file.isFile && file.length() > 0) return file
            if (!File(work, "$name.aria2").exists()) file.delete()
            stage(job, R.string.stage_connecting)
            if (!runAria2Process(job, work, url, name, selected.headers, conns, ca) || !active(job) || !file.isFile || file.length() == 0L) return null
            complete.writeText("complete")
            return file
        }
        fun failed(): DownloadAttempt? {
            if (!active(job)) return DownloadAttempt(false, true)
            cache.invalidate(job.url)
            // Keep partial .mp4/.m4a and .aria2 control files for resume; final output is only in dir (not .direct).
            Diag.add("download", "job ${job.id.take(8)} direct stage failed; partials kept; using yt-dlp")
            return null
        }
        try {
            val first = download(selected.videoUrl, "video.${selected.ext}") ?: return failed()
            val safeBase = (if (job.playlistIndex > 0) "%02d - ".format(job.playlistIndex) else "") +
                sanitizeFilename(job.title).ifBlank { "media_${job.id.take(8)}" }
            var output = first
            var ext = selected.ext
            if (needsMux) {
                val audio = download(selected.audioUrl!!, "audio.${selected.audioExt}") ?: return failed()
                stage(job, R.string.stage_converting)
                output = File(work, "final.mp4"); ext = "mp4"
                if (!runFfmpegProcess(job, listOf("-y", "-i", first.absolutePath, "-i", audio.absolutePath,
                        "-c", "copy", output.absolutePath))) return failed()
            } else if (job.kind == Kind.AUDIO && job.audioFormat == "mp3" && selected.ext != "mp3") {
                stage(job, R.string.stage_converting)
                output = File(work, "final.mp3"); ext = "mp3"
                if (!runFfmpegProcess(job, listOf("-y", "-i", first.absolutePath, "-vn", "-c:a", "libmp3lame",
                        "-q:a", "2", output.absolutePath))) return failed()
            }
            if (!active(job)) return DownloadAttempt(false, true)
            if (!output.isFile || output.length() == 0L || !output.renameTo(File(dir, "$safeBase.$ext"))) return failed()
            work.deleteRecursively()
            Diag.add("download", "job ${job.id.take(8)} direct-aria2 complete; finalized output")
            return DownloadAttempt(true, usedAria2 = true, usedSnapshot = true)
        } catch (e: Exception) {
            Diag.add("download", "direct stage ${e.javaClass.simpleName}; fallback if active")
            return failed()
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
            "--summary-interval=1",
            "--auto-save-interval=1",
            "--max-redirect=0"
        )
        if (ca.isFile) cmd += "--ca-certificate=${ca.absolutePath}"
        for ((k, v) in headers) {
            cmd += "--header=$k: $v"
        }
        val limit = Prefs.speedLimitBps(this)
        if (limit > 0) cmd += "--max-download-limit=$limit"
        cmd += url

        val transferAt = System.nanoTime()
        var firstProgress = false
        val pctRe = Regex("""\((\d{1,3})%\)""")
        val dlRe = Regex("""DL:([^\s\]]+)""")
        val etaRe = Regex("""ETA:([^\s\]]+)""")
        val exit = directProcesses.run(job.id, cmd, { active(job) }) { line ->
            val pct = pctRe.find(line)?.groupValues?.get(1)?.toFloatOrNull()
            if (pct != null && active(job)) {
                if (!firstProgress) {
                    firstProgress = true
                    Diag.add("timing", "job ${job.id.take(8)} first-progress=${elapsed(transferAt)}ms (not network first-byte)")
                }
                DownloadRepositories.queue.updateProgress(job.id, pct, etaRe.find(line)?.groupValues?.get(1).orEmpty(),
                    getString(R.string.stage_downloading) + " · " + dlRe.find(line)?.groupValues?.get(1).orEmpty())
                notifyActive()
            }
        }
        Diag.add("timing", "job ${job.id.take(8)} transfer=${elapsed(transferAt)}ms exit=$exit")
        return exit == 0
    }

    private fun runFfmpegProcess(job: Job, args: List<String>): Boolean {
        if (Ytdlp.ffmpegPath.isEmpty() || !active(job)) return false
        val start = System.nanoTime()
        val exit = directProcesses.run(job.id, listOf(Ytdlp.ffmpegPath) + args, { active(job) })
        Diag.add("timing", "job ${job.id.take(8)} conversion=${elapsed(start)}ms exit=$exit")
        return exit == 0 && active(job)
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

    /** No network retry for optional artwork. Hidden outputs cannot leak into publication. */
    private fun finalizeOutputs(job: Job, dir: File, inputs: List<File>): List<File> {
        if (job.kind == Kind.IMAGE) return inputs
        val outputs = mutableListOf<File>()
        val work = File(dir, ".post").apply { mkdirs() }
        for (input in inputs) {
            if (!active(job)) return emptyList()
            var media = input
            if (job.kind == Kind.AUDIO && job.audioFormat == "mp3" && media.extension.lowercase() != "mp3") {
                stage(job, R.string.stage_converting)
                val target = File(work, media.nameWithoutExtension + ".mp3")
                val code = directProcesses.run(job.id, listOf(Ytdlp.ffmpegPath, "-y", "-nostdin", "-i", media.absolutePath,
                    "-vn", "-codec:a", "libmp3lame", "-q:a", "0", target.absolutePath), { active(job) })
                if (!active(job)) return emptyList()
                check(code == 0 && target.length() > 0) { "MP3 conversion failed; source retained for recovery" }
                val final = File(media.parentFile, media.nameWithoutExtension + ".mp3")
                check(target.renameTo(final)) { "Could not finalize MP3" }
                media.delete(); media = final
            }
            if (Prefs.embedThumbnail(this)) {
                val image = media.parentFile?.listFiles()?.firstOrNull {
                    it.isFile && it.nameWithoutExtension == media.nameWithoutExtension &&
                        it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp")
                }
                var embedded = false
                if (image != null && Ytdlp.ffmpegReady) {
                    val target = File(work, "cover-" + media.name)
                    val args = AttemptPolicy.artworkArgs(media, image, target)
                    if (args != null) {
                        stage(job, R.string.stage_converting)
                        val code = runCatching { directProcesses.run(job.id, listOf(Ytdlp.ffmpegPath) + args, { active(job) }) }.getOrDefault(-1)
                        if (!active(job)) return emptyList()
                        if (code == 0 && target.length() > 0) embedded = target.renameTo(media)
                        target.delete()
                    }
                }
                if (!embedded) DownloadRepositories.queue.update(job.id) {
                    it.copy(warning = getString(R.string.artwork_skipped))
                }
            }
            outputs.add(media)
        }
        return outputs
    }

    private fun outputTemplate(job: Job): String = when {
        job.playlist -> "%(playlist_title,playlist_id|Collection)s/%(playlist_index)02d - %(title).120B.%(ext)s"
        job.playlistIndex > 0 -> "${"%02d".format(job.playlistIndex)} - %(title).120B.%(ext)s"
        else -> "%(title).120B.%(ext)s"
    }

    private fun snapshot(dir: File): Map<String, Long> =
        dir.walkTopDown().filter { it.isFile }.associate { it.absolutePath to it.lastModified() }

    private fun newFiles(dir: File, before: Map<String, Long>, kind: Kind = Kind.VIDEO): List<File> {
        val fresh = dir.walkTopDown()
            .filter { JobFiles.publishable(dir, it, kind) }
            .filter { before[it.absolutePath] != it.lastModified() || before[it.absolutePath] == null }
            .sortedBy { it.absolutePath }
            .toList()
        if (fresh.isNotEmpty()) return fresh
        return dir.walkTopDown()
            .filter { JobFiles.publishable(dir, it, kind) }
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
            this, 0,
            Intent(this, com.mediahub.grabber.next.NextDesignActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply { if (ongoing) putExtra(com.mediahub.grabber.next.NextDesignActivity.EXTRA_OPEN_DOWNLOADS, true) },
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
            val ids = DownloadRepositories.queue.running().map { it.id }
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
        runCatching {
            val n = buildNotification("Media Grabber", text, 0, true)
            val typedOk = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIF_ID, n)
                }
            }.isSuccess
            if (!typedOk) {
                runCatching { startForeground(NOTIF_ID, n) }
            }
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        // PR 4: Shut down coordinator and all processes
        coordinator.shutdown()
        directProcesses.close()
        stopForegroundCompat()
        scope.cancel()
        super.onDestroy()
    }
}
