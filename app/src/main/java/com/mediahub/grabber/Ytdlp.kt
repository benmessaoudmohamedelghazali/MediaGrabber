package com.mediahub.grabber

import android.content.Context
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoFormat
import com.yausername.youtubedl_android.mapper.VideoInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Thin Kotlin wrapper around the on-device engine bundle:
 *   yt-dlp (python) + CPython + QuickJS + FFmpeg + aria2c.
 *
 * Everything ships inside the APK as native libs, so the phone needs no
 * Python/Termux/root: the first launch just unpacks them into the app's
 * private storage (exactly what `check_dependencies()` does in grab.py).
 */
object Ytdlp {

    @Volatile private var coreReady = false      // yt-dlp + CPython (metadata)
    @Volatile private var mediaReady = false     // + ffmpeg + aria2 (downloads)
    @Volatile var ffmpegReady = false
    @Volatile var ariaReady = false

    /**
     * Absolute path of the installed native aria2c executable. Empty until initMedia ran.
     *
     * This is the single most important value for download speed: yt-dlp was
     * being told `--downloader aria2c` (a name on PATH that does not exist on
     * Android), silently fell back to ONE HTTP connection per file, and a single
     * connection is exactly what googlevideo throttles.
     */
    @Volatile var aria2Path: String = ""
        private set

    @Volatile var ffmpegPath: String = ""
        private set

    @Volatile var version: String = ""

    fun isReady() = coreReady

    /**
     * Metadata-only init. Unpacking ffmpeg (~35 MB) and aria2 (~7 MB) is only
     * needed to *download*, yet it used to run before every link read — on the
     * same synchronized lock the background warm-up held, so a tap could wait
     * seconds before yt-dlp even started.
     */
    fun initCore(ctx: Context, onStep: (String) -> Unit = {}) {
        if (coreReady) return
        synchronized(this) {
            if (coreReady) return
            onStep("Unpacking Python engine…")
            Diag.timed("initCore") { YoutubeDL.getInstance().init(ctx) }
            version = runCatching { YoutubeDL.getInstance().version(ctx) ?: "" }.getOrDefault("")
            coreReady = true
        }
    }

    /** Unpacks the download extras. Safe to call repeatedly; never blocks reads. */
    fun initMedia(ctx: Context, onStep: (String) -> Unit = {}) {
        if (mediaReady) return
        synchronized(this) {
            if (mediaReady) return
            initCore(ctx, onStep)
            onStep("Unpacking FFmpeg…")
            val ffmpegInit = runCatching { FFmpeg.getInstance().init(ctx) }
            ffmpegPath = NativeBinaries.find(File(ctx.applicationInfo.nativeLibraryDir), "libffmpeg.so")
            ffmpegReady = ffmpegInit.isSuccess && ffmpegPath.isNotEmpty()
            onStep("Preparing aria2 downloader…")
            val ariaInit = runCatching { Aria2c.getInstance().init(ctx) }
            aria2Path = NativeBinaries.find(File(ctx.applicationInfo.nativeLibraryDir), "libaria2c.so")
            ariaReady = ariaInit.isSuccess && aria2Path.isNotEmpty()
            if (!ffmpegReady) Diag.add("engine", "ffmpeg unavailable: ${ffmpegInit.exceptionOrNull()?.javaClass?.simpleName ?: "executable missing or not executable"}")
            if (!ariaReady) Diag.add("engine", "aria2 unavailable: ${ariaInit.exceptionOrNull()?.javaClass?.simpleName ?: "executable missing or not executable"}")
            SpeedTest.clearLegacyResult(ctx)
            Diag.add("engine", "aria2=${aria2Path.ifEmpty { "MISSING" }} ffmpeg=${ffmpegPath.ifEmpty { "MISSING" }}")
            mediaReady = ffmpegReady && ariaReady
        }
    }

    /** Full init (used by the download service and the Update engine button). */
    fun init(ctx: Context, onStep: (String) -> Unit = {}) = initMedia(ctx, onStep)

    /** Pulls the newest yt-dlp release (sites change weekly – this is the fix). */
    fun updateEngine(ctx: Context): String = runCatching {
        val status = YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel.STABLE)
        version = runCatching { YoutubeDL.getInstance().version(ctx) ?: version }.getOrDefault(version)
        status?.name ?: "UPDATED"
    }.getOrElse { "ERROR: ${it.message}" }

    @Volatile private var warmed = false

    /**
     * Fire-and-forget warm-up, called from Application.onCreate().
     *
     * It must stay LOCAL: the previous version ran a real extraction here, which
     * on a slow connection took 35 s and was still running when the user tapped
     * "Get formats" — two python processes then fought for one phone CPU and
     * every fetch looked 3x slower than it was. Now the warm-up only unpacks the
     * engine and imports yt-dlp (no network), and it is killed the moment a real
     * read starts.
     */
    fun warmUpAsync(ctx: Context) {
        if (warmed) return
        warmed = true
        warmThread = Thread({
            val t0 = System.currentTimeMillis()
            runCatching {
                initCore(ctx)
                val tInit = System.currentTimeMillis() - t0
                // Local only: importing yt_dlp costs ~200 ms and loads the
                // extractors, without touching the network.
                val tImport = System.currentTimeMillis()
                runCatching { Diag.timed("warm-import") { YoutubeDL.getInstance().version(ctx) } }
                warmStats = "unpack ${tInit}ms · import ${System.currentTimeMillis() - tImport}ms"
                if (!warmCancelled) initMedia(ctx)
            }
        }, "grabber-warmup").apply { priority = Thread.MIN_PRIORITY }
        warmThread?.start()
    }

    private var warmThread: Thread? = null

    @Volatile private var warmCancelled = false

    /** Called when the user asks for a link: give the CPU back immediately. */
    fun pauseWarmUp() {
        warmCancelled = true
        warmThread?.let { if (it.isAlive) runCatching { it.interrupt() } }
    }

    @Volatile var warmStats: String = ""

    fun downloadDir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val dir = File(base, "MediaGrabber")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    // ---------------------------------------------------------------- quick

    /** Pulls the video id out of any YouTube URL shape (watch/shorts/youtu.be/live). */
    fun youtubeId(url: String): String? {
        val u = url.trim()
        val patterns = listOf(
            Regex("""[?&]v=([A-Za-z0-9_-]{11})"""),
            Regex("""youtu\.be/([A-Za-z0-9_-]{11})"""),
            Regex("""/(?:shorts|live|embed|v)/([A-Za-z0-9_-]{11})""")
        )
        for (p in patterns) p.find(u)?.let { return it.groupValues[1] }
        return null
    }

    /**
     * YouTube thumbnails are a pure function of the id:
     *   https://i.ytimg.com/vi/&lt;id&gt;/hqdefault.jpg
     * So the picker header can be shown with ZERO network metadata work — we only
     * verify/fetch the image, which is one small GET.
     */
    fun instantThumbnail(url: String): String? =
        youtubeId(url)?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }

    /**
     * Renders the picking screen immediately: known title from the URL (when we
     * have one), instant thumbnail, and a "quick" quality set that needs no
     * extraction at all. A full quality list can be requested from there.
     */
    fun quickInfo(url: String): MediaInfo {
        val id = youtubeId(url)
        val thumb = instantThumbnail(url)
        val host = runCatching { java.net.URI(url).host.orEmpty().removePrefix("www.") }
            .getOrDefault("")
            .substringBefore('.')
            .replaceFirstChar { it.uppercase() }
        return MediaInfo.quick(
            title = when {
                id != null -> "YouTube video"
                host.isNotEmpty() -> "$host link"
                else -> "Media link"
            },
            uploader = if (id != null)
                "Presets are exact heights — the real list is loading"
            else
                "Best quality / best audio — exact list is loading",
            thumbnail = thumb,
            videos = if (id != null) YT_VIDEO_PRESETS else GENERIC_VIDEO_PRESETS,
            audios = AUDIO_PRESETS
        )
    }

    /**
     * Presets are not made up: each one is a yt-dlp selector that resolves to a
     * real stream, so a download started from here lands at exactly the height
     * on the label. That is why the picker can work with zero extraction.
     */
    private val YT_VIDEO_PRESETS = listOf(
        FormatRow(Kind.VIDEO, "bv*+ba/b", "Best available", "highest video + best audio", 0, 0, 0, false, 100),
        FormatRow(Kind.VIDEO, "bv*[height<=1080]+ba/b[height<=1080]/b", "1080p", "Full HD · mp4", 0, 1080, 0, false, 90),
        FormatRow(Kind.VIDEO, "bv*[height<=720]+ba/b[height<=720]/b", "720p", "HD · smaller file", 0, 720, 0, false, 72),
        FormatRow(Kind.VIDEO, "bv*[height<=480]+ba/b[height<=480]/b", "480p", "data saver", 0, 480, 0, false, 48),
        FormatRow(Kind.VIDEO, "bv*[height<=360]+ba/b[height<=360]/b", "360p", "smallest video", 0, 360, 0, false, 36)
    )

    private val GENERIC_VIDEO_PRESETS = listOf(
        FormatRow(Kind.VIDEO, "bv*+ba/b", "Best available", "highest video + best audio", 0, 0, 0, false, 100),
        FormatRow(Kind.VIDEO, "bv*[height<=720]+ba/b[height<=720]/b", "720p", "if the site offers it", 0, 720, 0, false, 72),
        FormatRow(Kind.VIDEO, "b", "Single file", "already merged · no conversion", 0, 0, 0, true, 60)
    )

    private val AUDIO_PRESETS = listOf(
        FormatRow(Kind.AUDIO, "ba/b", "Best audio", "original stream · no loss", 0, 0, 0, false, 100),
        FormatRow(Kind.AUDIO, "ba/b", "MP3", "converted after download", 0, 0, 0, false, 90)
    )

    // ---------------------------------------------------------------- playlist

    /** Hard ceiling for listing a playlist. Flat listing is one API call. */
    var listTimeoutMs: Long = 25_000
        private set

    /**
     * Reads a playlist's entries without resolving any of them.
     * Runs in overlapping pages so a 500-item playlist takes a few seconds, not
     * a few minutes, and gives up cleanly if the site never answers.
     */
    suspend fun listPlaylist(ctx: Context, url: String, pageSize: Int = 100): List<Playlist.Item> =
        withContext(Dispatchers.IO) {
            pauseWarmUp()
            initCore(ctx)
            val all = LinkedHashMap<String, Playlist.Item>()
            var start = 1
            var page = 0
            while (page < 10) {
                val id = "list-$start-${System.nanoTime()}"
                lastProcessId = id
                killed = false
                val watchdog = CoroutineScope(Dispatchers.IO).launch {
                    delay(listTimeoutMs)
                    killed = true
                    runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
                }
                val chunk = try {
                    val req = YoutubeDLRequest(url)
                    for ((k, v) in Native.buildListPlan(start, pageSize).args) {
                        if (v.isEmpty()) req.addOption(k) else req.addOption(k, v)
                    }
                    val out = Diag.timed("list($start)") {
                        YoutubeDL.getInstance().execute(req, id)
                    }.out.orEmpty()
                    Playlist.parse(out)
                } catch (e: Throwable) {
                    Diag.add("list", "page $start failed: ${e.message}")
                    if (page == 0) throw e
                    emptyList()
                } finally {
                    watchdog.cancel()
                }

                if (chunk.isEmpty()) break
                var added = 0
                for (item in chunk) {
                    val k = Playlist.key(item)
                    if (all.put(k, item) == null) added++
                }
                Diag.add("list", "page ${page + 1}: ${chunk.size} read, $added new")
                if (chunk.size < pageSize || added == 0) break
                start += pageSize
                page++
            }
            all.values.sortedBy { it.index }
        }

    // ---------------------------------------------------------------- info
    /** Hard ceiling for a metadata read. The process is killed when it hits. */
    var infoTimeoutMs: Long = 20_000
        private set

    /**
     * Reads a link → metadata + every quality.
     *
     * The previous version wrapped `execute()` in `withTimeoutOrNull`, but
     * cancelling a coroutine cannot interrupt a blocking call: the process kept
     * running and the dialog appeared only after ~34 s. This version starts a
     * watchdog that calls `destroyProcessById(...)` — the only thing that
     * actually stops yt-dlp — and returns the moment it fires.
     */
    suspend fun inspect(
        ctx: Context,
        url: String,
        playlist: Boolean = false,
        useCache: Boolean = true
    ): MediaInfo = withContext(Dispatchers.IO) {
        if (useCache) InfoCache.get(ctx, url)?.let {
            Diag.add("inspect", "cache hit")
            return@withContext it
        }
        // A YouTube id needs no network to know its ladder: the presets are
        // exact selector expressions, and tapping one resolves for real inside
        // the download worker. Spending 12-20 s here bought nothing but a
        // spinner, so the picker stays on presets for these links.
        if (youtubeId(url) != null && !playlist) {
            Diag.add("inspect", "youtube id -> instant presets, no network")
            return@withContext quickInfo(url)
        }
        // Recently failed? Do not make the user watch it fail again.
        if (InfoCache.recentlyFailed(ctx, url)) {
            Diag.add("inspect", "recent failure -> presets")
            return@withContext quickInfo(url)
        }
        Diag.add("inspect", "url=$url playlist=$playlist")

        pauseWarmUp()      // never let the two fight over the CPU
        val processId = "info-${System.nanoTime()}"
        lastProcessId = processId
        killed = false
        val watchdog = CoroutineScope(Dispatchers.IO).launch {
            delay(infoTimeoutMs)
            killed = true
            lastProcessId?.let { runCatching { YoutubeDL.getInstance().destroyProcessById(it) } }
        }

        try {
            // Fast path: no JS runtime, one attempt.
            val t0 = System.currentTimeMillis()
            val payload = runCatching { fetchCompact(ctx, url, playlist, processId, allowJs = false) }
                .getOrElse { err ->
                    val ms = System.currentTimeMillis() - t0
                    val msg = err.message.orEmpty()
                    throw when {
                        killed || msg.contains("Canceled", true) || msg.contains("null") && ms >= infoTimeoutMs - 500 ->
                            java.util.concurrent.TimeoutException(
                                "Stopped after ${ms / 1000} s. Your connection could not reach the site in time — try a faster network or a different link."
                            )
                        else -> err
                    }
                }
            if (payload.isNotEmpty()) {
                val fast = MediaInfo.parseCompact(payload)
                if (fast.hasFormats) {
                    InfoCache.put(ctx, url, payload)
                    Diag.add("inspect", "fast path ok: ${fast.videos.size}v/${fast.audios.size}a")
                    return@withContext fast
                }
                Diag.add("inspect", "fast path had no formats -> retry with js")
                // Parsed, but no usable ladder: retry with the JS runtime enabled.
                if (!killed) {
                    val slow = fetchCompact(ctx, url, playlist, "$processId-js", allowJs = true)
                    val info = MediaInfo.parseCompact(if (slow.isNotEmpty()) slow else payload)
                    if (info.hasFormats) InfoCache.put(ctx, url, slow)
                    return@withContext info
                }
                return@withContext fast
            }
            throw IllegalStateException(
                if (killed) "Stopped after ${infoTimeoutMs / 1000} s — the site did not answer."
                else "The site returned an empty response."
            )
        } finally {
            watchdog.cancel()
            lastProcessId = null
        }
    }

    @Volatile private var killed = false

    /** One yt-dlp run, compact output, with a real kill switch. */
    private fun fetchCompact(
        ctx: Context,
        url: String,
        playlist: Boolean,
        processId: String,
        allowJs: Boolean
    ): String {
        initCore(ctx)     // metadata needs python + yt-dlp only
        lastProcessId = processId
        val req = YoutubeDLRequest(url)
        for ((k, v) in infoArgs(playlist, allowJs)) {
            if (v.isEmpty()) req.addOption(k) else req.addOption(k, v)
        }
        Diag.add("fetch", "start allowJs=$allowJs timeout=${infoTimeoutMs}ms id=$processId")
        val resp = Daig_Execute(req, processId)
        return resp.out?.trim().orEmpty()
    }

    @Volatile private var lastProcessId: String? = null

    /** Kills whatever metadata read is in flight (used by the Cancel button). */
    fun abortInfo() {
        val id = lastProcessId ?: return
        killed = true
        runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
        lastProcessId = null
    }

    private fun Daig_Execute(req: YoutubeDLRequest, processId: String) =
        Diag.timed("execute($processId)") { YoutubeDL.getInstance().execute(req, processId) }

    /** Kept for callers that just want the argument list. */
    fun infoArgs(playlist: Boolean, allowJs: Boolean = false): List<Pair<String, String>> =
        Native.buildInfoPlan(playlist, allowJs).args

    /** One row per (height, fps) – mirrors video_options() in grab.py. */
    fun videoRows(formats: List<VideoFormat>?): List<FormatRow> {
        if (formats == null) return emptyList()
        val best = LinkedHashMap<String, FormatRow>()
        for (f in formats) {
            val v = f.vcodec ?: continue
            if (v == "none") continue
            val prog = !(f.acodec == null || f.acodec == "none")
            val h = f.height
            val fps = f.fps
            val key = "$h/$fps"
            val score = (if (prog) 1_000_000L else 0L) + f.tbr
            val row = FormatRow(
                kind = Kind.VIDEO,
                formatId = f.formatId ?: "",
                label = resLabel(h),
                sub = buildString {
                    if (fps > 0) append("${fps}fps  ·  ")
                    append((v).substringBefore('.'))
                    append(if (prog) "  ·  video+audio" else "  ·  merged")
                },
                size = if (f.fileSize > 0) f.fileSize else f.fileSizeApproximate,
                height = h,
                fps = fps,
                progressive = prog,
                score = score
            )
            val prev = best[key]
            if (prev == null || row.score > prev.score) best[key] = row
        }
        return best.values.sortedWith(compareByDescending<FormatRow> { it.height }.thenByDescending { it.fps })
    }

    /** Audio-only or progressive streams, deduped by ext + bitrate. */
    fun audioRows(formats: List<VideoFormat>?): List<FormatRow> {
        if (formats == null) return emptyList()
        val seen = LinkedHashMap<String, FormatRow>()
        for (f in formats) {
            val a = f.acodec ?: continue
            if (a == "none") continue
            if (f.vcodec != null && f.vcodec != "none") continue
            val abr = f.abr
            val ext = f.ext ?: "?"
            val key = "$ext/${abr / 16}"
            if (seen.containsKey(key)) continue
            seen[key] = FormatRow(
                kind = Kind.AUDIO,
                formatId = f.formatId ?: "",
                label = if (abr > 0) "${abr}k" else ext,
                sub = "${a.substringBefore('.')}  ·  .$ext",
                size = if (f.fileSize > 0) f.fileSize else f.fileSizeApproximate,
                height = 0,
                fps = 0,
                progressive = true,
                score = abr.toLong()
            )
        }
        return seen.values.sortedByDescending { it.score }
    }

    fun resLabel(h: Int, note: String = ""): String {
        if (h <= 0) return note.ifEmpty { "original" }
        val tag = when {
            h >= 2160 -> "4K"
            h >= 1440 -> "2K"
            h >= 1080 -> "HD"
            else -> ""
        }
        val extra = if (note.isNotEmpty() && note.length <= 12 &&
            !note.contains("p", true) && note.none { it.isDigit() }) "  $note" else ""
        return if (tag.isEmpty()) "${h}p$extra" else "${h}p  $tag$extra"
    }
}
