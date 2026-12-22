package com.mediahub.grabber.engine

import com.mediahub.grabber.ExtractionPolicy
import com.mediahub.grabber.Kind
import com.mediahub.grabber.MediaInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Fast, pure-Kotlin YouTube Innertube `/player` resolver (no Android, WebView, Cookie or Log dependencies).
 *
 * Preferred path for single YouTube videos: VISIONOS 1.02 (`101`) with cached `visitorData` in both
 * `context.client.visitorData` and `X-Goog-Visitor-Id`, falling back to ANDROID 20.10.38 (`3`).
 * VISIONOS streams are preferred for direct download (ANDROID adaptive URLs on some videos give 403).
 *
 * Only direct `https` `streamingData.formats` + `adaptiveFormats` `url` entries are used:
 * `signatureCipher`-only, blank-url, `hlsManifestUrl` and SABR `serverAbrStreamingUrl` values are ignored.
 * `potProvider` is invoked ONLY after bot-gate responses (`LOGIN_REQUIRED` or HTTP 403), never on the happy path.
 */
class YouTubeFastResolver(
    private val fetcher: (HttpRequest) -> HttpResponse = defaultHttpFetcher,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val logger: (String) -> Unit = {}
) {
    data class HttpRequest(
        val url: String,
        val headers: Map<String, String>,
        val body: String,
        val connectTimeoutMs: Int,
        val readTimeoutMs: Int
    )

    data class HttpResponse(val status: Int, val body: String)

    data class Parsed(
        val info: MediaInfo,
        val snapshotJson: String,
        val candidates: List<DirectStreamCache.StreamCandidate>,
        val clientName: String
    )

    data class Result(
        val info: MediaInfo,
        val snapshotJson: String,
        val candidates: List<DirectStreamCache.StreamCandidate>,
        val clientName: String
    )

    private data class ClientSpec(
        val name: String,
        val version: String,
        val headerId: String,
        val userAgent: String,
        val fields: Map<String, Any>
    )

    private data class AudioFmt(
        val id: String,
        val url: String,
        val ext: String,
        val acodec: String,
        val abrKbps: Double,
        val filesize: Long?,
        val approxSize: Long?
    )

    private data class VideoFmt(
        val id: String,
        val url: String,
        val ext: String,
        val vcodec: String,
        val acodec: String,
        val progressive: Boolean,
        val height: Int,
        val fps: Int,
        val tbrKbps: Double,
        val filesize: Long?,
        val approxSize: Long?
    )

    private class AttemptOutcome(val parsed: Parsed?, val botGate: Boolean)

    private val visitorLock = Any()
    private var cachedVisitorData: String? = null
    private var visitorFetchedAtMs: Long = 0L

    companion object {
        const val VISITOR_URL = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false"
        const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        const val VISITOR_TTL_MS = 30L * 60L * 1000L

        val defaultInstance: YouTubeFastResolver by lazy { YouTubeFastResolver() }

        private val WEB_VISITOR_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private val VISIONOS = ClientSpec(
            name = "VISIONOS",
            version = "1.02",
            headerId = "101",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            fields = mapOf(
                "deviceMake" to "Apple",
                "deviceModel" to "RealityDevice17,1",
                "osName" to "visionOS",
                "osVersion" to "26.5.23O471"
            )
        )

        private val ANDROID = ClientSpec(
            name = "ANDROID",
            version = "20.10.38",
            headerId = "3",
            userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip",
            fields = mapOf(
                "androidSdkVersion" to 30,
                "osName" to "Android",
                "osVersion" to "11"
            )
        )

        private val INNERTUBE_ALLOWED_HEADERS = setOf(
            "content-type", "user-agent", "x-youtube-client-name", "x-youtube-client-version",
            "x-goog-visitor-id", "origin", "referer", "accept"
        )

        private fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { String.format(Locale.ROOT, "%02x", it) }

        /**
         * Stable resume identity for YouTube direct downloads: SHA-256 of (videoId|videoFormatId|audioFormatId).
         * Never includes signed URLs or `expire`, so refreshed URLs keep partials and `.aria2` files.
         */
        fun stableIdentity(videoId: String, videoFormatId: String, audioFormatId: String?): String =
            sha256Hex("$videoId|$videoFormatId|${audioFormatId.orEmpty()}")

        /**
         * Optional rescue-only `?pot=` URL parameter for googlevideo URLs.
         * NEVER touches itag 18. Keeps existing raw query encoding (`sig`, `lsparams`, etc.) intact.
         */
        fun withPot(url: String, pot: String?): String {
            if (pot.isNullOrBlank() || !StreamSafety.webUrl(url)) return url
            return runCatching {
                val uri = URI(url)
                val parts = uri.rawQuery.orEmpty().split('&').filter { it.isNotBlank() }
                var isItag18 = false
                val kept = ArrayList<String>(parts.size + 1)
                for (part in parts) {
                    val rawKey = part.substringBefore('=')
                    val key = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey)
                    val rawVal = part.substringAfter('=', "")
                    val decodedVal = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
                    if (key == "itag" && (rawVal == "18" || decodedVal == "18")) isItag18 = true
                    if (key == "pot") continue // replace any previous pot token cleanly
                    kept.add(part)
                }
                if (isItag18) return@runCatching url
                kept.add("pot=" + URLEncoder.encode(pot, "UTF-8"))
                val rawPath = uri.rawPath.orEmpty().ifEmpty { "/" }
                "${uri.scheme}://${uri.rawAuthority}$rawPath?${kept.joinToString("&")}"
            }.getOrDefault(url)
        }

        /**
         * Default blocking HTTP POST used on Android (and JVM). Explicit outgoing header allowlist:
         * Cookie / Authorization / arbitrary headers can never be sent by this fetcher.
         */
        val defaultHttpFetcher: (HttpRequest) -> HttpResponse = { req ->
            val conn = URL(req.url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = req.connectTimeoutMs.coerceIn(500, 15_000)
                conn.readTimeout = req.readTimeoutMs.coerceIn(500, 20_000)
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                for ((k, v) in req.headers) {
                    if (k.lowercase(Locale.ROOT) in INNERTUBE_ALLOWED_HEADERS &&
                        v.none { it < ' ' || it == '\u007f' }
                    ) {
                        conn.setRequestProperty(k, v)
                    }
                }
                val bytes = req.body.toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8_192)
                    var total = 0
                    while (total <= 8 * 1024 * 1024) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toString("UTF-8")
                }.orEmpty()
                HttpResponse(status, body)
            } finally {
                conn.disconnect()
            }
        }
    }

    /** Last cached `visitorData` (read-only peek for optional rescue bindings). */
    fun cachedVisitorData(): String? = synchronized(visitorLock) { cachedVisitorData }

    private fun log(message: String) {
        runCatching { logger(message) }
    }

    private fun remainingMs(startMs: Long, timeoutMs: Long): Long =
        (timeoutMs - (clock() - startMs)).coerceAtLeast(0L)

    /**
     * Resolves a single YouTube video (real videoId required; `/playlist?list=` returns null).
     * Synchronous pure function; runs on caller's IO thread and checks `cancelled` between steps.
     * Populates `DirectStreamCache` on success; returns null on failure so callers can run yt-dlp.
     */
    fun resolve(
        url: String,
        timeoutMs: Long = 7_000L,
        cancelled: () -> Boolean = { false },
        potProvider: (() -> String?)? = null
    ): Result? {
        if (cancelled() || !ExtractionPolicy.isYouTubeUrl(url)) return null
        val videoId = ExtractionPolicy.youtubeId(url) ?: return null
        val budget = timeoutMs.coerceIn(800L, 20_000L)
        val startMs = clock()
        var sawBotGate = false

        // 1) Preferred: VISIONOS with cached/fetched visitorData.
        val vd1 = visitorData(forceRefresh = false, maxMs = minOf(2_500L, remainingMs(startMs, budget)), cancelled = cancelled)
        if (cancelled()) return null
        val first = runPlayer(VISIONOS, videoId, vd1, null, remainingMs(startMs, budget), cancelled)
        if (cancelled()) return null
        if (first.parsed != null) {
            // Opportunistically fetch ANDROID for muxed progressive `formats` (e.g. itag 18 when available)
            // without replacing VISIONOS direct URLs on shared adaptive itags.
            val rem = remainingMs(startMs, budget)
            val merged = if (rem > 1_200L && !cancelled()) {
                val androidJson = runAndroidFormats(videoId, vd1, minOf(2_500L, rem - 300L), cancelled)
                if (androidJson != null) mergeProgressive(first.parsed, androidJson, ANDROID.userAgent) else first.parsed
            } else first.parsed
            return finish(merged, url)
        }
        if (first.botGate) sawBotGate = true
        if (remainingMs(startMs, budget) <= 0L) return null

        // Only refresh visitorData and retry VISIONOS when bot-gated; avoid extra visitor_id calls on unrelated failures.
        var latestVisitor: String? = vd1
        if (first.botGate && remainingMs(startMs, budget) > 2_000L) {
            val vdFresh = visitorData(forceRefresh = true, maxMs = minOf(2_000L, remainingMs(startMs, budget)), cancelled = cancelled)
            if (cancelled()) return null
            if (!vdFresh.isNullOrBlank()) latestVisitor = vdFresh
            val second = runPlayer(VISIONOS, videoId, latestVisitor, null, remainingMs(startMs, budget), cancelled)
            if (second.parsed != null) return finish(second.parsed, url)
            if (second.botGate) sawBotGate = true
            if (cancelled() || remainingMs(startMs, budget) <= 0L) return null
        }

        // ANDROID 20.10.38 fallback (only when VISIONOS did not produce usable direct formats).
        val third = runPlayer(ANDROID, videoId, latestVisitor, null, remainingMs(startMs, budget), cancelled)
        if (third.parsed != null) return finish(third.parsed, url)
        if (third.botGate) sawBotGate = true

        // Rescue ONLY for bot-gates, never on the happy path, and only when budget remains.
        if (!sawBotGate || potProvider == null || cancelled() || remainingMs(startMs, budget) < 3_000L) return null
        val pot = runCatching { potProvider() }.getOrNull()
        if (pot.isNullOrBlank() || cancelled()) return null
        val rescue = runPlayer(VISIONOS, videoId, latestVisitor, pot, remainingMs(startMs, budget), cancelled)
        return rescue.parsed?.let { finish(it, url) }
    }

    private fun finish(parsed: Parsed, sourceUrl: String): Result {
        runCatching { DirectStreamCache.put(sourceUrl, parsed.info.title, parsed.candidates) }
        return Result(parsed.info, parsed.snapshotJson, parsed.candidates, parsed.clientName)
    }

    /** Runs one `/player` POST; never throws (transport errors -> AttemptOutcome(null, false)). */
    private fun runPlayer(
        spec: ClientSpec,
        videoId: String,
        visitor: String?,
        pot: String?,
        budgetLeftMs: Long,
        cancelled: () -> Boolean
    ): AttemptOutcome {
        if (cancelled()) return AttemptOutcome(null, false)
        val timeoutBudget = budgetLeftMs.coerceIn(400L, 5_500L)
        val connectMs = timeoutBudget.coerceAtMost(3_000L).toInt()
        val readMs = timeoutBudget.coerceAtMost(5_000L).toInt()
        val body = buildPlayerBody(spec, videoId, visitor, pot).toString()
        val headers = linkedMapOf(
            "Content-Type" to "application/json",
            "User-Agent" to spec.userAgent,
            "X-YouTube-Client-Name" to spec.headerId,
            "X-YouTube-Client-Version" to spec.version,
            "Origin" to "https://www.youtube.com",
            "Referer" to "https://www.youtube.com/"
        )
        if (!visitor.isNullOrBlank()) headers["X-Goog-Visitor-Id"] = visitor

        val resp = try {
            fetcher(HttpRequest(PLAYER_URL, headers, body, connectMs, readMs))
        } catch (t: Throwable) {
            log("${spec.name} http error: ${t.javaClass.simpleName}")
            return AttemptOutcome(null, false)
        }
        if (cancelled()) return AttemptOutcome(null, false)
        val root = runCatching { JSONObject(resp.body) }.getOrNull()
        val statusObj = root?.optJSONObject("playabilityStatus")?.optString("status")
        val botGate = statusObj == "LOGIN_REQUIRED" || statusObj.orEmpty().contains("BOT", true) || resp.status == 403
        if (resp.status !in 200..299 || root == null) {
            log("${spec.name} http ${resp.status}")
            return AttemptOutcome(null, botGate)
        }
        val parsed = parsePlayer(root, videoId, userAgent = spec.userAgent, clientName = spec.name)
        if (parsed == null) log("${spec.name} unusable status=${statusObj.orEmpty()}")
        return AttemptOutcome(parsed, botGate)
    }

    private fun buildPlayerBody(spec: ClientSpec, videoId: String, visitor: String?, pot: String?): JSONObject {
        val client = JSONObject().apply {
            put("clientName", spec.name)
            put("clientVersion", spec.version)
            put("hl", "en")
            put("gl", "US")
            put("userAgent", spec.userAgent)
            if (!visitor.isNullOrBlank()) put("visitorData", visitor)
            for ((k, v) in spec.fields) put(k, v)
        }
        return JSONObject().apply {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put("context", JSONObject().put("client", client))
            if (!pot.isNullOrBlank()) {
                put("serviceIntegrityDimensions", JSONObject().put("poToken", pot))
            }
        }
    }

    private fun visitorData(forceRefresh: Boolean, maxMs: Long, cancelled: () -> Boolean): String? =
        synchronized(visitorLock) {
            val now = clock()
            val cached = cachedVisitorData
            if (!forceRefresh && !cached.isNullOrBlank() && now - visitorFetchedAtMs in 0 until VISITOR_TTL_MS) {
                return cached
            }
            if (cancelled()) return cached?.takeIf { it.isNotBlank() }
            val budget = maxMs.coerceAtLeast(500L)
            val body = """{"context":{"client":{"clientName":"WEB","clientVersion":"2.20260101.00.00","hl":"en","gl":"US"}}}"""
            val resp = try {
                fetcher(
                    HttpRequest(
                        url = VISITOR_URL,
                        headers = mapOf(
                            "Content-Type" to "application/json",
                            "User-Agent" to WEB_VISITOR_UA,
                            "Origin" to "https://www.youtube.com"
                        ),
                        body = body,
                        connectTimeoutMs = budget.toInt().coerceIn(500, 2_500),
                        readTimeoutMs = budget.toInt().coerceIn(500, 4_000)
                    )
                )
            } catch (t: Throwable) {
                log("visitor_id failed: ${t.javaClass.simpleName}")
                null
            }
            val fresh = resp?.takeIf { it.status in 200..299 }?.body
                ?.let { b -> runCatching { JSONObject(b).optJSONObject("responseContext")?.optString("visitorData") }.getOrNull() }
                ?.takeIf { it.isNotBlank() }
            if (fresh != null) {
                cachedVisitorData = fresh
                visitorFetchedAtMs = clock()
                fresh
            } else {
                cached?.takeIf { it.isNotBlank() }
            }
        }

    /**
     * Pure parser for Innertube `/player` JSON.
     * Returns MediaInfo + snapshot JSON (compatible with MediaInfo.parseCompact, ExtractionSnapshots and InfoCache compact)
     * + matching DirectStreamCache StreamCandidates. Pure: does not touch global caches.
     */
    fun parsePlayer(
        root: JSONObject,
        videoId: String,
        userAgent: String,
        clientName: String = "VISIONOS"
    ): Parsed? {
        val status = root.optJSONObject("playabilityStatus")?.optString("status")
        if (status != "OK") return null
        val sd = root.optJSONObject("streamingData") ?: return null
        val details = root.optJSONObject("videoDetails")
        if (details?.optBoolean("isLiveContent", false) == true) return null

        val durationSec: Int = details?.let { d ->
            val ls = d.optString("lengthSeconds", "")
            (ls.toDoubleOrNull() ?: d.optDouble("lengthSeconds", 0.0)).toInt()
        }?.coerceAtLeast(0) ?: 0

        val audioMap = LinkedHashMap<String, AudioFmt>()
        val adaptive = sd.optJSONArray("adaptiveFormats")
        val muxedFormats = sd.optJSONArray("formats")

        // 1) Audio-only formats (m4a / webm opus) from adaptiveFormats; dedupe repeated itags (139/140/251).
        for (i in 0 until (adaptive?.length() ?: 0)) {
            val f = adaptive?.optJSONObject(i) ?: continue
            val url = f.optString("url", "").trim()
            if (url.isEmpty() || !StreamSafety.webUrl(url)) continue // skips blank url and signatureCipher-only
            val itag = f.optInt("itag", 0)
            if (itag <= 0) continue
            val mime = f.optString("mimeType", "")
            val baseMime = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
            val ext = when (baseMime) {
                "audio/mp4" -> "m4a"
                "audio/webm" -> "webm"
                else -> continue
            }
            val id = itag.toString()
            if (audioMap.containsKey(id)) continue
            val codecs = codecsOf(mime)
            val acodec = codecs.firstOrNull()?.takeIf { it.isNotBlank() && it != "none" }
                ?: if (ext == "m4a") "mp4a.40.2" else "opus"
            val bitrateBps = f.optLong("averageBitrate", 0L).takeIf { it > 0 } ?: f.optLong("bitrate", 0L)
            val abrKbps = (bitrateBps / 1000.0).takeIf { it > 0 } ?: 0.0
            val clen = exactLength(f)
            val approx = if (clen == null) estimateBytes(abrKbps, durationSec) else 0L
            audioMap[id] = AudioFmt(id, url, ext, acodec, abrKbps, clen, approx.takeIf { it > 0 })
        }

        // Preferred companion audio for non-progressive mp4: m4a itag 140 first, then best m4a.
        val pairAudio: AudioFmt? = audioMap["140"]
            ?: audioMap.values.filter { it.ext == "m4a" }.maxByOrNull { it.abrKbps }

        val videoMap = LinkedHashMap<String, VideoFmt>()
        // 2) Non-progressive video/mp4 only (muxes cleanly with m4a into mp4 via -c copy).
        for (i in 0 until (adaptive?.length() ?: 0)) {
            val f = adaptive?.optJSONObject(i) ?: continue
            val url = f.optString("url", "").trim()
            if (url.isEmpty() || !StreamSafety.webUrl(url)) continue
            val itag = f.optInt("itag", 0)
            if (itag <= 0) continue
            val mime = f.optString("mimeType", "")
            val baseMime = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
            if (baseMime != "video/mp4") continue
            val h = f.optInt("height", 0)
            if (h <= 0) continue
            val id = itag.toString()
            if (videoMap.containsKey(id)) continue
            val vcodec = codecsOf(mime).firstOrNull()?.takeIf { it.isNotBlank() && it != "none" } ?: continue
            val fps = f.optDouble("fps", 0.0).takeIf { it > 0 }?.toInt() ?: f.optInt("fps", 0)
            val bitrateBps = f.optLong("averageBitrate", 0L).takeIf { it > 0 } ?: f.optLong("bitrate", 0L)
            val tbrKbps = (bitrateBps / 1000.0).takeIf { it > 0 } ?: 0.0
            val clen = exactLength(f)
            val approx = if (clen == null) estimateBytes(tbrKbps, durationSec) else 0L
            videoMap[id] = VideoFmt(id, url, "mp4", vcodec, "none", false, h, fps, tbrKbps, clen, approx.takeIf { it > 0 })
        }

        // 3) Muxed progressive formats from streamingData.formats ONLY (`progressive = true` ONLY for muxed).
        for (i in 0 until (muxedFormats?.length() ?: 0)) {
            val f = muxedFormats?.optJSONObject(i) ?: continue
            val url = f.optString("url", "").trim()
            if (url.isEmpty() || !StreamSafety.webUrl(url)) continue
            val itag = f.optInt("itag", 0)
            if (itag <= 0) continue
            val mime = f.optString("mimeType", "")
            val baseMime = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
            if (baseMime != "video/mp4" && baseMime != "video/webm") continue
            val ext = if (baseMime == "video/mp4") "mp4" else "webm"
            val h = f.optInt("height", 0)
            if (h <= 0) continue
            val id = itag.toString()
            val codecs = codecsOf(mime)
            val vcodec = codecs.firstOrNull()?.takeIf { it.isNotBlank() && it != "none" } ?: continue
            val acodec = codecs.getOrNull(1)?.takeIf { it.isNotBlank() && it != "none" }
                ?: if (ext == "mp4") "mp4a.40.2" else "opus"
            val fps = f.optDouble("fps", 0.0).takeIf { it > 0 }?.toInt() ?: f.optInt("fps", 0)
            val bitrateBps = f.optLong("averageBitrate", 0L).takeIf { it > 0 } ?: f.optLong("bitrate", 0L)
            val tbrKbps = (bitrateBps / 1000.0).takeIf { it > 0 } ?: 0.0
            val clen = exactLength(f)
            val approx = if (clen == null) estimateBytes(tbrKbps, durationSec) else 0L
            // Progressive muxed streams never carry a separate audioUrl.
            videoMap[id] = VideoFmt(id, url, ext, vcodec, acodec, true, h, fps, tbrKbps, clen, approx.takeIf { it > 0 })
        }

        if (videoMap.isEmpty() && audioMap.isEmpty()) return null

        val dlHeaders = mapOf("User-Agent" to userAgent)
        val emittedVideos = videoMap.values.filter { it.progressive || pairAudio != null }
        val candidates = ArrayList<DirectStreamCache.StreamCandidate>()
        for (v in emittedVideos) {
            if (v.progressive) {
                candidates += DirectStreamCache.StreamCandidate(
                    formatId = v.id, kind = Kind.VIDEO, height = v.height, progressive = true,
                    videoUrl = v.url, audioUrl = null, ext = v.ext, headers = dlHeaders,
                    audioFormatId = null, audioExt = "m4a", vcodec = v.vcodec
                )
            } else if (pairAudio != null) {
                candidates += DirectStreamCache.StreamCandidate(
                    formatId = v.id, kind = Kind.VIDEO, height = v.height, progressive = false,
                    videoUrl = v.url, audioUrl = pairAudio.url, ext = "mp4", headers = dlHeaders,
                    audioFormatId = pairAudio.id, audioExt = "m4a", vcodec = v.vcodec
                )
            }
        }
        // Order audio candidates with itag 140 m4a first so `ba/b` MP3 selection picks m4a 140.
        val orderedAudios = audioMap.values.sortedWith(
            compareBy<AudioFmt> { if (it.id == "140") 0 else 1 }
                .thenByDescending { it.ext == "m4a" }
                .thenByDescending { it.abrKbps }
        )
        for (a in orderedAudios) {
            candidates += DirectStreamCache.StreamCandidate(
                formatId = a.id, kind = Kind.AUDIO, height = 0, progressive = true,
                videoUrl = a.url, audioUrl = null, ext = a.ext, headers = dlHeaders
            )
        }
        val capped = candidates.take(64)
        val keptVideoIds = capped.filter { it.kind == Kind.VIDEO }.mapTo(HashSet()) { it.formatId }
        val keptAudioIds = capped.filter { it.kind == Kind.AUDIO }.mapTo(HashSet()) { it.formatId }

        val title = details?.optString("title")?.ifEmpty { null } ?: "YouTube video"
        val author = details?.optString("author")?.ifEmpty { null } ?: "YouTube"
        val thumbObj = details?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        var thumb = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        if (thumbObj != null) {
            for (i in thumbObj.length() - 1 downTo 0) {
                val u = thumbObj.optJSONObject(i)?.optString("url").orEmpty()
                if (u.startsWith("https://")) { thumb = u; break }
            }
        }

        val snapshot = JSONObject().apply {
            put("_type", "video")
            put("id", videoId)
            put("title", title)
            put("uploader", author)
            put("duration", durationSec)
            put("thumbnail", thumb)
            put("extractor", "youtube")
            put("extractor_key", "Youtube")
            put("webpage_url", "https://www.youtube.com/watch?v=$videoId")
            put("is_live", false)
            put("http_headers", JSONObject().put("User-Agent", userAgent))
        }
        val arr = JSONArray()
        for (v in emittedVideos) {
            if (v.id !in keptVideoIds) continue
            arr.put(JSONObject().apply {
                put("format_id", v.id)
                put("url", v.url)
                put("protocol", "https")
                put("ext", v.ext)
                put("height", v.height)
                put("fps", v.fps)
                put("vcodec", v.vcodec)
                put("acodec", if (v.progressive) v.acodec else "none")
                put("tbr", v.tbrKbps)
                if (v.filesize != null) put("filesize", v.filesize)
                else if (v.approxSize != null) put("filesize_approx", v.approxSize)
            })
        }
        for (a in audioMap.values) {
            if (a.id !in keptAudioIds) continue
            arr.put(JSONObject().apply {
                put("format_id", a.id)
                put("url", a.url)
                put("protocol", "https")
                put("ext", a.ext)
                put("vcodec", "none")
                put("acodec", a.acodec)
                put("abr", a.abrKbps)
                if (a.filesize != null) put("filesize", a.filesize)
                else if (a.approxSize != null) put("filesize_approx", a.approxSize)
            })
        }
        snapshot.put("formats", arr)

        // Use MediaInfo's own parser so FormatRow sub/labels/progressive/estimated follow app conventions.
        val info = MediaInfo.parseCompact(snapshot.toString())
        if (!info.hasFormats || !parsedCandidatesCoverAll(info, candidates)) return null
        return Parsed(info, snapshot.toString(), candidates, clientName)
    }

    /** Fetches ANDROID `/player` JSON root directly (best-effort, short budget) for muxed progressive formats. */
    private fun runAndroidFormats(videoId: String, visitor: String?, budgetMs: Long, cancelled: () -> Boolean): JSONObject? {
        if (cancelled() || budgetMs < 500L) return null
        val body = buildPlayerBody(ANDROID, videoId, visitor, null).toString()
        val headers = mapOf(
            "Content-Type" to "application/json",
            "User-Agent" to ANDROID.userAgent,
            "X-YouTube-Client-Name" to ANDROID.headerId,
            "X-YouTube-Client-Version" to ANDROID.version,
            "Origin" to "https://www.youtube.com"
        )
        val resp = runCatching {
            fetcher(HttpRequest(PLAYER_URL, headers, body, budgetMs.coerceAtMost(1_500L).toInt(), budgetMs.coerceAtMost(2_200L).toInt()))
        }.getOrNull() ?: return null
        if (resp.status !in 200..299 || cancelled()) return null
        return runCatching { JSONObject(resp.body) }.getOrNull()
    }

    /** Adds ANDROID `streamingData.formats` muxed progressive entries (like itag 18) not already present. */
    fun mergeProgressive(base: Parsed, androidRoot: JSONObject, androidUserAgent: String): Parsed {
        val status = androidRoot.optJSONObject("playabilityStatus")?.optString("status")
        if (status != "OK") return base
        val sd = androidRoot.optJSONObject("streamingData") ?: return base
        if (androidRoot.optJSONObject("videoDetails")?.optBoolean("isLiveContent", false) == true) return base
        val formats = sd.optJSONArray("formats") ?: return base
        val existingIds = base.candidates.filter { it.kind == Kind.VIDEO }.mapTo(HashSet()) { it.formatId }
        val snap = runCatching { JSONObject(base.snapshotJson) }.getOrNull() ?: return base
        val arr = snap.optJSONArray("formats") ?: return base
        val extra = ArrayList<DirectStreamCache.StreamCandidate>()
        val extraJson = ArrayList<JSONObject>()
        val dur = base.info.durationSec
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            val u = f.optString("url", "").trim()
            if (u.isEmpty() || !StreamSafety.webUrl(u)) continue
            val id = f.optInt("itag", 0).toString().takeIf { it != "0" } ?: continue
            if (id in existingIds) continue
            val mime = f.optString("mimeType", "")
            val baseMime = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
            if (baseMime != "video/mp4" && baseMime != "video/webm") continue
            val h = f.optInt("height", 0)
            if (h <= 0) continue
            val codecs = codecsOf(mime)
            val vc = codecs.firstOrNull() ?: continue
            val ac = codecs.getOrNull(1) ?: if (baseMime == "video/mp4") "mp4a.40.2" else "opus"
            val ext = if (baseMime == "video/mp4") "mp4" else "webm"
            val fps = f.optDouble("fps", 0.0).toInt()
            val rate = ((f.optLong("averageBitrate", 0L).takeIf { it > 0 } ?: f.optLong("bitrate", 0L)) / 1000.0).takeIf { it > 0 } ?: 0.0
            val clen = exactLength(f)
            val approx = if (clen == null) estimateBytes(rate, dur) else 0L
            existingIds.add(id)
            extra += DirectStreamCache.StreamCandidate(
                formatId = id, kind = Kind.VIDEO, height = h, progressive = true,
                videoUrl = u, audioUrl = null, ext = ext,
                headers = mapOf("User-Agent" to androidUserAgent),
                audioFormatId = null, audioExt = "m4a", vcodec = vc
            )
            extraJson += JSONObject().apply {
                put("format_id", id)
                put("url", u)
                put("protocol", "https")
                put("ext", ext)
                put("height", h)
                put("fps", fps)
                put("vcodec", vc)
                put("acodec", ac)
                put("tbr", rate)
                if (clen != null) put("filesize", clen) else if (approx > 0) put("filesize_approx", approx)
            }
        }
        if (extra.isEmpty()) return base
        val combined = (base.candidates + extra).take(64)
        val keepV = combined.filter { it.kind == Kind.VIDEO }.mapTo(HashSet()) { it.formatId }
        val keepA = combined.filter { it.kind == Kind.AUDIO }.mapTo(HashSet()) { it.formatId }
        val finalArr = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val fid = o.optString("format_id")
            if (o.optString("vcodec") == "none") { if (fid in keepA) finalArr.put(o) }
            else if (fid in keepV) finalArr.put(o)
        }
        for (o in extraJson) if (o.optString("format_id") in keepV) finalArr.put(o)
        snap.put("formats", finalArr)
        val info = runCatching { MediaInfo.parseCompact(snap.toString()) }.getOrNull() ?: return base
        if (!info.hasFormats || !parsedCandidatesCoverAll(info, combined)) return base
        return Parsed(info, snap.toString(), combined, base.clientName)
    }

    private fun parsedCandidatesCoverAll(info: MediaInfo, candidates: List<DirectStreamCache.StreamCandidate>): Boolean {
        val valid = candidates.filter { StreamSafety.valid(it) }.take(64)
        val byKey = valid.associateBy { "${it.kind.name}:${it.formatId}" }
        return (info.videos + info.audios).all { row ->
            val c = byKey["${row.kind.name}:${row.formatId}"] ?: return@all false
            c.progressive == row.progressive && c.height == row.height
        }
    }

    private fun exactLength(f: JSONObject): Long? {
        val raw: Long? = when (val v = f.opt("contentLength")) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull()
            else -> null
        }
        return raw?.takeIf { it > 0L }
    }

    private fun estimateBytes(bitrateKbps: Double, durationSec: Int): Long {
        if (!bitrateKbps.isFinite() || durationSec <= 0 || bitrateKbps <= 0.0) return 0L
        val estimate = bitrateKbps * 1000.0 / 8.0 * durationSec.toDouble()
        return if (estimate.isFinite() && estimate in 1.0..(Long.MAX_VALUE.toDouble() / 2.0)) estimate.toLong() else 0L
    }

    private fun codecsOf(mime: String): List<String> {
        val key = "codecs=\""
        val start = mime.indexOf(key, ignoreCase = true)
        if (start < 0) return emptyList()
        val from = start + key.length
        val end = mime.indexOf('"', from)
        val raw = if (end > from) mime.substring(from, end) else mime.substring(from)
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }
}
