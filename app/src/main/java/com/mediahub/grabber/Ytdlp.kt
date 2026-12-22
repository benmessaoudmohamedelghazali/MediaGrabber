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

    const val BUNDLED_VERSION = "2026.12.12"

    @Volatile private var fastYtResolver: com.mediahub.grabber.engine.YouTubeFastResolver? = null

    /** Pure-Innertube fast YouTube resolver shared by picker inspection and direct download lookup. */
    fun fastYouTubeResolver(): com.mediahub.grabber.engine.YouTubeFastResolver =
        fastYtResolver ?: synchronized(this) {
            fastYtResolver ?: com.mediahub.grabber.engine.YouTubeFastResolver(
                logger = { msg -> Diag.add("fast-yt", msg) }
            ).also { fastYtResolver = it }
        }

    /** Bundled Bellard QuickJS binary from library:0.18.1 jni (`2025-04-26`), in nativeLibraryDir. */
    fun quickJsRuntimePath(ctx: Context): String {
        val dir = ctx.applicationInfo.nativeLibraryDir ?: return ""
        val f = File(dir, "libqjs.so")
        return if (f.isFile) f.absolutePath else ""
    }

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
            val restored = restoreBundledYtdlp(ctx)
            if (restored) {
                runCatching { InfoCache.clear(ctx) }
                runCatching { com.mediahub.grabber.engine.DirectStreamCache.clear() }
                ExtractionSnapshots.store.clear()
            }
            runCatching { Prefs.setDlpVersion(ctx, BUNDLED_VERSION) }
            version = BUNDLED_VERSION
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

    /**
     * The wrapper's init_ytdlp only copies its bundled zipapp when no yt-dlp file exists yet, and the AAR's
     * own zipapp is older (2025.11.12 without the current player client/ejs setup). Restore the app's pinned
     * bundled 2026.12.12 zipapp (app/src/main/res/raw/ytdlp, includes yt_dlp_ejs 0.9.0) whenever it differs.
     * Returns true when files were replaced.
     */
    private fun restoreBundledYtdlp(ctx: Context): Boolean {
        val dir = File(File(ctx.noBackupFilesDir, "youtubedl-android"), "yt-dlp")
        val target = File(dir, "yt-dlp")
        val bundled = ctx.resources.openRawResource(com.yausername.youtubedl_android.R.raw.ytdlp).use { it.readBytes() }
        if (target.isFile && target.length() == bundled.size.toLong()) {
            val same = runCatching { target.inputStream().use { it.readBytes() }.contentEquals(bundled) }.getOrDefault(false)
            if (same) {
                target.setExecutable(true, false)
                return false
            }
        }
        dir.mkdirs()
        val tmp = File(dir, "yt-dlp.bundled.tmp")
        tmp.writeBytes(bundled)
        tmp.setExecutable(true, false)
        if (target.exists() && !target.delete()) tmp.delete()
        if (!tmp.renameTo(target)) {
            target.writeBytes(bundled)
            target.setExecutable(true, false)
            tmp.delete()
        }
        Diag.add("engine", "restored bundled yt-dlp build")
        return true
    }

    /** Network engine updates are disabled: keep the pinned bundled yt-dlp and restore it locally. */
    fun updateEngine(ctx: Context): String = runCatching {
        initCore(ctx)
        restoreBundledYtdlp(ctx)
        version = runCatching { YoutubeDL.getInstance().version(ctx) ?: version }.getOrDefault(version)
        version.ifEmpty { "bundled" }
    }.getOrElse { version.ifEmpty { "bundled" } }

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
    fun youtubeId(url: String): String? = ExtractionPolicy.youtubeId(url)

    /** Private engine cache: signatures/player data, not persisted direct media URLs. */
    fun extractionCacheDir(ctx: Context): String = File(ctx.cacheDir, "extractor").apply {
        mkdirs() // Another batch worker may create it concurrently.
        check(isDirectory) { "Could not prepare extraction cache" }
    }.absolutePath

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
        if (com.mediahub.grabber.engine.PhotoPosts.directImage(url)) {
            val post = com.mediahub.grabber.engine.PhotoPosts.Post("Photo", listOf(com.mediahub.grabber.engine.PhotoPosts.Photo(url)))
            com.mediahub.grabber.engine.PhotoPosts.remember(url, post)
            return MediaInfo.quick("Photo", "Web", url, emptyList(), emptyList(), post.rows())
        }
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
            uploader = when {
                id != null -> "Quality presets — tap Load exact qualities for available streams"
                com.mediahub.grabber.engine.FastMetaProbe.isDirectStream(url) -> "Direct media — choose video or audio"
                else -> "Quality presets — checking available streams"
            },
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
        FormatRow(Kind.VIDEO, ExtractionPolicy.BEST_H264_SELECTOR, "Best available", "H.264 MP4  ·  video+audio", 0, 0, 0, true, 100),
        FormatRow(Kind.VIDEO, ExtractionPolicy.h264MergeChain(1080), "1080p", "H.264 MP4  ·  video+audio", 0, 1080, 0, true, 90),
        FormatRow(Kind.VIDEO, ExtractionPolicy.h264MergeChain(720), "720p", "H.264 MP4  ·  video+audio", 0, 720, 0, true, 72),
        FormatRow(Kind.VIDEO, ExtractionPolicy.h264MergeChain(480), "480p", "H.264 MP4  ·  video+audio", 0, 480, 0, true, 48),
        // itag 18 is a single progressive mp4 with avc1 video and mp4a audio on android_vr/android_sdkless.
        FormatRow(Kind.VIDEO, "18/b[height<=360]/b", "360p", "mp4 single file  ·  video+audio", 0, 360, 0, true, 36)
    )

    private val GENERIC_VIDEO_PRESETS = listOf(
        FormatRow(Kind.VIDEO, "bv*+ba/b", "Best available", "highest video + best audio", 0, 0, 0, false, 100),
        FormatRow(Kind.VIDEO, "bv*[height<=720]+ba/b[height<=720]/b", "720p", "if the site offers it", 0, 720, 0, false, 72),
        FormatRow(Kind.VIDEO, "b", "Single file", "already merged · no conversion", 0, 0, 0, true, 60)
    )

    private val AUDIO_PRESETS = listOf(
        FormatRow(Kind.AUDIO, "ba[ext=m4a]/ba/b", "Best audio", "m4a original · no re-encode", 0, 0, 0, true, 100),
        FormatRow(Kind.AUDIO, "ba/b", "MP3", "converted after download", 0, 0, 0, false, 90, audioFormat = "mp3")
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
    suspend fun listPlaylist(ctx: Context, url: String, pageSize: Int = 100, request: MetadataRequest = MetadataRequest()): List<Playlist.Item> =
        withContext(Dispatchers.IO) {
            if (com.mediahub.grabber.engine.NativeYouTubePlaylist.playlistId(url) != null) {
                val fastList = Diag.timed("native-list") {
                    com.mediahub.grabber.engine.NativeYouTubePlaylist.fetch(url)
                }
                if (!fastList.isNullOrEmpty()) {
                    Diag.add("list", "native-list ok: ${fastList.size} item(s)")
                    return@withContext fastList
                }
            }
            pauseWarmUp()
            initCore(ctx)
            val all = LinkedHashMap<String, Playlist.Item>()
            var start = 1
            var page = 0
            while (page < 10) {
                val chunk = try {
                    val req = YoutubeDLRequest(url)
                    for ((k, v) in ExtractionPolicy.cachedArgs(Native.buildListPlan(start, pageSize).args, extractionCacheDir(ctx))) {
                        if (v.isEmpty()) req.addOption(k) else req.addOption(k, v)
                    }
                    val out = Diag.timed("list($start)") {
                        request.execute(listTimeoutMs) { pid -> YoutubeDL.getInstance().execute(req, pid) }
                    }.out.orEmpty()
                    Playlist.parse(out)
                } catch (e: Throwable) {
                    Diag.add("list", "page $start failed: ${e.message}")
                    if (page == 0) throw e
                    emptyList()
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
    private val inspections = InspectionFlights<MediaInfo>()
    suspend fun inspect(
        ctx: Context, url: String, playlist: Boolean = false, useCache: Boolean = true,
        request: MetadataRequest = MetadataRequest()
    ): MediaInfo = inspections.await("${ExtractionPolicy.cacheKey(url)}|$playlist|$useCache|$version", request) { owned ->
        owned.startBudget(infoTimeoutMs)
        Diag.timed("inspection-total") { inspectOnce(ctx.applicationContext, url, playlist, useCache, owned) }
    }

    private suspend fun inspectOnce(
        ctx: Context,
        url: String,
        playlist: Boolean = false,
        useCache: Boolean = true,
        request: MetadataRequest = MetadataRequest()
    ): MediaInfo = withContext(Dispatchers.IO) {
        if (useCache) InfoCache.get(ctx, url)?.let {
            Diag.add("inspect", "cache hit")
            return@withContext it
        }
        if (!playlist && youtubeId(url) == null) {
            val isInstagram = com.mediahub.grabber.engine.FastMetaProbe.detectPlatform(url) ==
                com.mediahub.grabber.engine.FastMetaProbe.Platform.INSTAGRAM
            // Instagram video pages often return the page shell quickly but make a full format
            // listing very slow. Keep initial link intake bounded; resolve the chosen preset when
            // the user starts the download rather than blocking the quality picker for 20+ seconds.
            val photoBudget = if (isInstagram) 2_800L else 5_000L
            val photos = com.mediahub.grabber.engine.PhotoPosts.extract(
                url, minOf(photoBudget, request.remainingMs()), cancelled = { request.cancelled }
            )
            if (photos != null && !photos.hasVideo) {
                val photoInfo = MediaInfo.quick(photos.title, "Web", photos.photos.firstOrNull()?.url,
                    emptyList(), emptyList(), photos.rows())
                InfoCache.putNative(url, photoInfo)
                return@withContext photoInfo
            }
            val socialBudget = if (isInstagram) 3_500L else 5_000L
            val fastSocial = Diag.timed("native-social") {
                com.mediahub.grabber.engine.SocialExtractors.extract(
                    url, minOf(socialBudget, request.remainingMs())
                ) { request.cancelled }
            }
            if (fastSocial != null && fastSocial.hasFormats) {
                Diag.add("inspect", "native-social ok: ${fastSocial.videos.size}v/${fastSocial.audios.size}a")
                val combined = if (photos != null) MediaInfo.quick(fastSocial.title, fastSocial.uploader,
                    fastSocial.thumbnail, fastSocial.videos, fastSocial.audios, photos.rows()) else fastSocial
                InfoCache.putNative(url, combined)
                return@withContext combined
            }
            if (photos != null) {
                // A mixed carousel can expose its photos even when video extraction is blocked.
                val combined = MediaInfo.quick(photos.title, "Web", photos.photos.firstOrNull()?.url,
                    GENERIC_VIDEO_PRESETS, emptyList(), photos.rows())
                InfoCache.putNative(url, combined)
                return@withContext combined
            }
            if (isInstagram) {
                val presets = quickInfo(url)
                Diag.add("inspect", "instagram native miss; returning fast presets instead of waiting for a full format crawl")
                return@withContext MediaInfo.quick(
                    title = fastSocial?.title ?: presets.title,
                    uploader = fastSocial?.uploader ?: presets.uploader,
                    thumbnail = fastSocial?.thumbnail ?: presets.thumbnail,
                    videos = fastSocial?.videos?.takeIf { it.isNotEmpty() } ?: presets.videos,
                    audios = fastSocial?.audios?.takeIf { it.isNotEmpty() } ?: presets.audios,
                    images = photos?.rows().orEmpty()
                )
            }
        }
        // Fast YouTube Innertube resolution (VISIONOS preferred, ANDROID progressive/formats support).
        // Pure HTTP — no Python engine boot — typically <2s. On failure/timeout falls through to yt-dlp.
        if (!playlist && youtubeId(url) != null && !request.cancelled) {
            val fast = try {
                inspectYouTubeFast(ctx, url, playlist, request)
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (request.cancelled) throw e else null
            } catch (e: Throwable) {
                Diag.add("inspect", "fast youtube failed: ${e.javaClass.simpleName}; falling back to yt-dlp")
                null
            }
            if (fast != null && fast.hasFormats) return@withContext fast
        }

        val sourceHost = runCatching { java.net.URI(url).host?.lowercase(java.util.Locale.ROOT) }.getOrNull()
            ?.take(120) ?: "unknown"
        Diag.add("inspect", "source=$sourceHost playlist=$playlist")

        try {
        pauseWarmUp()      // never let the two fight over the CPU
        // Fast path without QuickJS first; retry with QuickJS only if it returned
        // without usable formats (never double-wait after a timeout or cancellation).
        var payload = try {
            fetchFullInfo(ctx, url, playlist, request, allowJs = false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: java.util.concurrent.TimeoutException) {
            throw e
        } catch (e: Throwable) {
            if (AttemptPolicy.stopped(e)) throw kotlinx.coroutines.CancellationException("Inspection stopped", e)
            ""
        }
        var info = if (payload.isNotEmpty()) runCatching { MediaInfo.parseCompact(payload) }.getOrNull() else null
        if (info == null || !info.hasFormats) {
            payload = fetchFullInfo(ctx, url, playlist, request, allowJs = true)
            check(payload.isNotEmpty()) { "The site returned an empty response." }
            check(payload.length <= 8 * 1024 * 1024) { "Metadata response is too large" }
            info = MediaInfo.parseCompact(payload)
        } else {
            check(payload.length <= 8 * 1024 * 1024) { "Metadata response is too large" }
        }
        if (info.hasFormats) {
            val compact = ExtractionSnapshots.compactForCache(payload)
            if (MediaInfo.parseCompact(compact).hasFormats) InfoCache.put(ctx, url, compact)
            val reusable = ExtractionSnapshots.store.put(url, payload, version, playlist)
            Diag.add("inspect", "fresh extraction handoff available=$reusable")
        }
        Diag.add("inspect", "one pass: ${info.videos.size}v/${info.audios.size}a")
        info
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Throwable) {
            // YouTube native Innertube extraction is a last-resort fallback AFTER yt-dlp,
            // because its itag ids (client-specific) must not be what the picker downloads.
            if (youtubeId(url) != null && !request.cancelled) {
                val rem = try { request.remainingMs() } catch (te: java.util.concurrent.TimeoutException) { 0L }
                if (rem > 1_500L) {
                    Diag.add("inspect", "yt-dlp youtube failed; native fallback (${e.javaClass.simpleName})")
                    val nativeInfo = runCatching {
                        com.mediahub.grabber.engine.NativeYouTubeExtractor.extract(url, minOf(4_000L, rem)) { request.cancelled }
                    }.getOrNull()
                    if (nativeInfo != null && nativeInfo.hasFormats) return@withContext nativeInfo
                }
            }
            throw e
        }
    }

    /** One yt-dlp run, compact output, with a real kill switch. */
    /**
     * Pure-Kotlin fast YouTube path used by `inspectOnce` before yt-dlp.
     * Shares ONE extraction with download: populates DirectStreamCache (inside resolver), fresh
     * ExtractionSnapshots (engine = Ytdlp.version = bundled 2026.12.12) and InfoCache compact rows.
     * Never touches pot / WebView on the happy path; never throws into the picker.
     */
    suspend fun inspectYouTubeFast(
        ctx: Context,
        url: String,
        playlist: Boolean,
        request: MetadataRequest
    ): MediaInfo? {
        val vid = youtubeId(url) ?: return null
        if (playlist || request.cancelled) return null
        val rem = runCatching { request.remainingMs() }.getOrDefault(0L)
        val budgetMs = minOf(7_000L, rem).coerceAtLeast(0L)
        if (budgetMs < 1_000L) return null
        val result = withContext(Dispatchers.IO) {
            runCatching {
                fastYouTubeResolver().resolve(
                    url = url,
                    timeoutMs = budgetMs,
                    cancelled = { request.cancelled },
                    potProvider = {
                        runCatching {
                            com.mediahub.grabber.engine.WebViewPoTokenProvider.potToken(ctx, vid, 4_500L)
                        }.getOrNull()
                    }
                )
            }.onFailure { e ->
                Diag.add("fast-yt", "resolve error: ${e.javaClass.simpleName}")
            }.getOrNull()
        } ?: return null
        if (request.cancelled || result.info.isCollection) return null
        runCatching { ExtractionSnapshots.store.put(url, result.snapshotJson, version.ifBlank { BUNDLED_VERSION }, false) }
        runCatching { InfoCache.put(ctx, url, ExtractionSnapshots.compactForCache(result.snapshotJson)) }
        Diag.add("inspect", "fast youtube ok (${result.clientName}): ${result.info.videos.size}v/${result.info.audios.size}a")
        return result.info
    }

    /**
     * Synchronous download-time YouTube direct lookup (IO thread): runs pure fast resolver, which populates
     * DirectStreamCache and registers ExtractionSnapshots so a subsequent yt-dlp fallback can also reuse it.
     */
    fun resolveYouTubeDirectNow(ctx: Context, url: String, timeoutMs: Long = 6_000L, cancelled: () -> Boolean = { false }): Boolean {
        val vid = youtubeId(url) ?: return false
        if (cancelled()) return false
        runCatching { initCore(ctx) }
        val result = runCatching {
            fastYouTubeResolver().resolve(
                url = url, timeoutMs = timeoutMs, cancelled = cancelled,
                potProvider = {
                    runCatching {
                        com.mediahub.grabber.engine.WebViewPoTokenProvider.potToken(ctx, vid, 4_500L)
                    }.getOrNull()
                }
            )
        }.getOrNull() ?: return false
        if (cancelled()) return false
        runCatching { ExtractionSnapshots.store.put(url, result.snapshotJson, version.ifBlank { BUNDLED_VERSION }, false) }
        return true
    }

    private suspend fun fetchFullInfo(
        ctx: Context,
        url: String,
        playlist: Boolean,
        request: MetadataRequest,
        allowJs: Boolean
    ): String {
        initCore(ctx)     // metadata needs python + yt-dlp only
        val req = YoutubeDLRequest(url)
        val isYt = ExtractionPolicy.isYouTubeUrl(url)
        // For YouTube fallback keep JS runtimes enabled: bundled libqjs.so (QuickJS 2025-04-26) is passed via --js-runtimes.
        val cleanInfoArgs = infoArgs(playlist, allowJs || isYt).filterNot {
            it.first == "--extractor-args" || (isYt && it.first == "--no-js-runtimes")
        }
        val ytArgs = if (ExtractionPolicy.isYouTubeUrl(url))
            cleanInfoArgs + ("--extractor-args" to ExtractionPolicy.YOUTUBE_EXTRACTOR_ARGS) else cleanInfoArgs
        for ((k, v) in ExtractionPolicy.cachedArgs(ytArgs, extractionCacheDir(ctx))) {
            if (v.isEmpty()) req.addOption(k) else req.addOption(k, v)
        }
        if (isYt) {
            val qjs = quickJsRuntimePath(ctx)
            if (qjs.isNotEmpty()) req.addOption("--js-runtimes", "quickjs:$qjs")
        }
        Diag.add("fetch", "start allowJs=$allowJs timeout=${infoTimeoutMs}ms request-local")
        val resp = request.execute(infoTimeoutMs) { pid -> Daig_Execute(req, pid) }
        return resp.out?.trim().orEmpty()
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
                    append(if (prog) "  ·  video+audio" else "  ·  video only")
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
