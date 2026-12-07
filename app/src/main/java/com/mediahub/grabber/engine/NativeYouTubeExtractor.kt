package com.mediahub.grabber.engine

import com.mediahub.grabber.Diag
import com.mediahub.grabber.FormatRow
import com.mediahub.grabber.Kind
import com.mediahub.grabber.MediaInfo
import com.mediahub.grabber.Ytdlp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

/**
 * Pure-Kotlin multi-client YouTube Innertube extractor (~250-600 ms, zero CPython startup).
 *
 * Cascades through `ANDROID` -> `MWEB` -> `WEB_EMBEDDED_PLAYER` using cached
 * `visitorData` plus integrated-browser YouTube cookies (when present) to bypass
 * bot-check prompts, and populates `DirectStreamCache` for direct `libaria2c.so` downloads.
 */
object NativeYouTubeExtractor {

    private const val ENDPOINT = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val VISITOR_ENDPOINT = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false"

    @Volatile
    private var cachedVisitorData: String? = null
    @Volatile
    private var visitorFetchedAt: Long = 0L

    private data class ClientSpec(
        val name: String,
        val version: String,
        val headerId: String,
        val userAgent: String,
        val extraClientFields: Map<String, Any>,
        val embedUrl: String? = null
    )

    private val CLIENTS = listOf(
        ClientSpec(
            name = "ANDROID",
            version = "20.10.38",
            headerId = "3",
            userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 15; en_US) gzip",
            extraClientFields = mapOf("androidSdkVersion" to 35, "osName" to "Android", "osVersion" to "15")
        ),
        ClientSpec(
            name = "MWEB",
            version = "2.20260101.00.00",
            headerId = "2",
            userAgent = "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            extraClientFields = mapOf("platform" to "MOBILE")
        ),
        ClientSpec(
            name = "WEB_EMBEDDED_PLAYER",
            version = "1.20260101.00.00",
            headerId = "56",
            userAgent = "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            extraClientFields = emptyMap(),
            embedUrl = "https://www.youtube.com/"
        )
    )

    @Volatile private var preferredClient: String? = null
    @Volatile private var preferredAt: Long = 0

    suspend fun extract(url: String, timeoutMs: Long = 5_000, cancelled: () -> Boolean = { false }): MediaInfo? = NativeHttp.budget(timeoutMs, cancelled) {
        val videoId = Ytdlp.youtubeId(url) ?: return@budget null
        val cookie = readBrowserCookie(url)
        val visitor = getOrFetchVisitorData(cookie)
        val preferred = preferredClient.takeIf { System.nanoTime() - preferredAt in 0..600_000_000_000L }
        for (client in CLIENTS.sortedBy { if (it.name == preferred) 0 else 1 }) {
            val info = runCatching { fetchPlayer(videoId, url, client, visitor, cookie) }
                .onFailure { Diag.add("native-yt", "${client.name} error: ${it.javaClass.simpleName}") }
                .getOrNull()
            if (info != null && info.hasFormats) {
                preferredClient = client.name; preferredAt = System.nanoTime()
                return@budget info
            }
        }
        null
    }

    private fun readBrowserCookie(url: String): String? = runCatching {
        val cm = android.webkit.CookieManager.getInstance()
        (cm?.getCookie("https://www.youtube.com") ?: cm?.getCookie(url))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun getOrFetchVisitorData(cookie: String?): String? {
        val now = System.currentTimeMillis()
        cachedVisitorData?.let { if (now - visitorFetchedAt < 30 * 60 * 1000L) return it }
        return runCatching {
            val body = """{"context":{"client":{"clientName":"WEB","clientVersion":"2.20260101.00.00"}}}"""
            val response = NativeHttp.request(VISITOR_ENDPOINT,
                if (cookie.isNullOrBlank()) emptyMap() else mapOf("Cookie" to cookie), body) ?: return@runCatching null
            val vd = JSONObject(response).optJSONObject("responseContext")?.optString("visitorData")?.takeIf { it.isNotBlank() }
            if (vd != null) { cachedVisitorData = vd; visitorFetchedAt = now }
            vd
        }.getOrNull()
    }

    private fun fetchPlayer(
        videoId: String,
        sourceUrl: String,
        client: ClientSpec,
        visitorData: String?,
        cookie: String?
    ): MediaInfo? {
        val clientObj = JSONObject().apply {
            put("clientName", client.name)
            put("clientVersion", client.version)
            put("hl", "en")
            put("gl", "US")
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
            for ((k, v) in client.extraClientFields) put(k, v)
        }
        val contextObj = JSONObject().apply {
            put("client", clientObj)
            if (client.embedUrl != null) {
                put("thirdParty", JSONObject().put("embedUrl", client.embedUrl))
            }
        }
        val body = JSONObject().apply {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put("context", contextObj)
            put("playbackContext", JSONObject().apply {
                put("contentPlaybackContext", JSONObject().apply {
                    put("html5Preference", "HTML5_PREF_WANTS")
                })
            })
        }.toString()

        val headers = buildMap {
            put("User-Agent", client.userAgent)
            put("X-YouTube-Client-Name", client.headerId)
            put("X-YouTube-Client-Version", client.version)
            put("Origin", "https://www.youtube.com")
            put("Referer", "https://www.youtube.com/")
            if (!visitorData.isNullOrBlank()) put("X-Goog-Visitor-Id", visitorData)
            if (!cookie.isNullOrBlank()) put("Cookie", cookie)
        }
        val response = NativeHttp.request(ENDPOINT, headers, body) ?: return null
        val root = JSONObject(response)
        if (root.optJSONObject("playabilityStatus")?.optString("status") != "OK") {
            Diag.add("native-yt", "${client.name} unavailable; trying next client")
            return null
        }
        return parsePlayerJson(videoId, root, sourceUrl, client.userAgent)
    }

    /** Pure JSON parser exposed for JVM unit tests and direct stream caching. */
    fun parsePlayerJson(
        videoId: String,
        root: JSONObject,
        sourceUrl: String? = null,
        userAgent: String = CLIENTS[0].userAgent,
        cookie: String? = null
    ): MediaInfo? {
        val status = root.optJSONObject("playabilityStatus")?.optString("status")
        if (status != "OK") return null

        val details = root.optJSONObject("videoDetails") ?: return null
        if (details.optBoolean("isLiveContent", false)) return null

        val streaming = root.optJSONObject("streamingData") ?: return null
        val videos = LinkedHashMap<String, FormatRow>()
        val audios = LinkedHashMap<String, FormatRow>()
        val codecs = mutableMapOf<String, List<String>>()
        val videoUrls = LinkedHashMap<String, Pair<String, String>>()
        val audioUrls = LinkedHashMap<String, Pair<String, String>>()
        var bestAudioUrl: String? = null
        var bestAudioScore = -1L
        var bestAudioId: String? = null
        var bestAudioExt = "m4a"

        fun parseArray(arr: JSONArray?, progressive: Boolean) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                val directUrl = f.optString("url")
                if (directUrl.isEmpty()) continue
                val itag = f.optInt("itag", 0)
                if (itag <= 0) continue
                val mime = f.optString("mimeType")
                codecs[itag.toString()] = mime.substringAfter("codecs=\"", "").substringBefore('"').split(',').map { it.trim() }
                val size = f.optString("contentLength").toLongOrNull() ?: 0L
                val bitrate = f.optLong("bitrate", 0L)

                if (mime.startsWith("video/")) {
                    val h = f.optInt("height", 0)
                    val fps = f.optInt("fps", 0)
                    if (h <= 0) continue
                    val ext = if (mime.contains("webm")) "webm" else "mp4"
                    val codec = mime.substringAfter("codecs=\"", "").substringBefore('"').substringBefore('.')
                    val key = "$h/$fps"
                    val score = (if (progressive) 1_000_000L else 0L) + bitrate / 1000L
                    val row = FormatRow(
                        kind = Kind.VIDEO,
                        formatId = itag.toString(),
                        label = Ytdlp.resLabel(h),
                        sub = buildString {
                            if (fps > 0) append("${fps}fps  ·  ")
                            if (codec.isNotEmpty()) append(codec).append("  ·  ")
                            append(if (progressive) "video+audio" else "merged")
                        },
                        size = size,
                        height = h,
                        fps = fps,
                        progressive = progressive,
                        score = score
                    )
                    val prev = videos[key]
                    if (prev == null || row.score > prev.score) {
                        videos[key] = row
                        videoUrls[row.formatId] = directUrl to ext
                    }
                } else if (mime.startsWith("audio/")) {
                    val abr = (bitrate / 1000L).toInt()
                    val ext = if (mime.contains("mp4")) "m4a" else "webm"
                    val codec = mime.substringAfter("codecs=\"", "").substringBefore('"').substringBefore('.')
                    val key = "$ext/${abr / 16}"
                    if (!audios.containsKey(key)) {
                        val row = FormatRow(
                            kind = Kind.AUDIO,
                            formatId = itag.toString(),
                            label = if (abr > 0) "${abr}k" else ext,
                            sub = "${codec.ifEmpty { ext }}  ·  .$ext",
                            size = size,
                            height = 0,
                            fps = 0,
                            progressive = true,
                            score = abr.toLong()
                        )
                        audios[key] = row
                        audioUrls[row.formatId] = directUrl to ext
                        if (ext == "m4a" && (bestAudioExt != "m4a" || row.score > bestAudioScore)) {
                            bestAudioScore = row.score
                            bestAudioUrl = directUrl
                            bestAudioId = itag.toString(); bestAudioExt = ext
                        } else if (bestAudioUrl == null && row.score > bestAudioScore) {
                            bestAudioScore = row.score
                            bestAudioUrl = directUrl
                            bestAudioId = itag.toString(); bestAudioExt = ext
                        }
                    }
                }
            }
        }

        parseArray(streaming.optJSONArray("formats"), progressive = true)
        parseArray(streaming.optJSONArray("adaptiveFormats"), progressive = false)

        if (videos.isEmpty() && audios.isEmpty()) return null

        val title = details.optString("title").ifEmpty { "YouTube video" }
        val author = details.optString("author").ifEmpty { "YouTube" }
        val dur = details.optString("lengthSeconds").toIntOrNull() ?: 0
        val thumb = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        if (!sourceUrl.isNullOrBlank()) {
            val headers = buildMap {
                put("User-Agent", userAgent)
            }
            val candidates = mutableListOf<DirectStreamCache.StreamCandidate>()
            for (v in videos.values) {
                val (vUrl, ext) = videoUrls[v.formatId] ?: continue
                candidates += DirectStreamCache.StreamCandidate(
                    formatId = v.formatId,
                    kind = Kind.VIDEO,
                    height = v.height,
                    progressive = v.progressive,
                    videoUrl = vUrl,
                    audioUrl = if (v.progressive) null else bestAudioUrl,
                    ext = ext,
                    headers = headers, audioFormatId = bestAudioId, audioExt = bestAudioExt
                )
            }
            for (a in audios.values) {
                val (aUrl, ext) = audioUrls[a.formatId] ?: continue
                candidates += DirectStreamCache.StreamCandidate(
                    formatId = a.formatId,
                    kind = Kind.AUDIO,
                    height = 0,
                    progressive = true,
                    videoUrl = aUrl,
                    audioUrl = null,
                    ext = ext,
                    headers = headers
                )
            }
            DirectStreamCache.put(sourceUrl, title, candidates)
        }

        val sortedVideos = videos.values.sortedWith(compareByDescending<FormatRow> { it.height }.thenByDescending { it.fps })
        val sortedAudios = audios.values.sortedByDescending { it.score }

        if (dur > 0) {
            val meta = JSONObject().apply {
                put("id", videoId); put("title", title); put("uploader", author)
                put("duration", dur); put("thumbnail", thumb)
            }
            val fmtArr = JSONArray()
            for (r in sortedVideos + sortedAudios) {
                fmtArr.put(JSONObject().apply {
                    put("format_id", r.formatId)
                    val realExt = (if (r.kind == Kind.AUDIO) audioUrls[r.formatId] else videoUrls[r.formatId])?.second ?: "mp4"
                    put("ext", realExt)
                    put("height", r.height); put("fps", r.fps)
                    put("vcodec", if (r.kind == Kind.VIDEO) codecs[r.formatId]?.firstOrNull().orEmpty().ifBlank { "video" } else "none")
                    put("acodec", if (r.kind == Kind.AUDIO) codecs[r.formatId]?.firstOrNull().orEmpty().ifBlank { "audio" } else if (r.progressive) codecs[r.formatId]?.getOrNull(1).orEmpty().ifBlank { "audio" } else "none")
                    put("abr", if (r.kind == Kind.AUDIO) r.score else 0)
                    put("tbr", r.score)
                    if (r.size > 0) put("filesize", r.size)
                })
            }
            return MediaInfo.parseCompact("$meta\n$fmtArr")
        }
        return MediaInfo.quick(title = title, uploader = author, thumbnail = thumb, videos = sortedVideos, audios = sortedAudios)
    }
}
