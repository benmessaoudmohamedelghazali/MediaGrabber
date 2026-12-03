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
 * Cascades through `ANDROID_VR` -> `IOS` -> `TVHTML5_SIMPLY_EMBEDDED_PLAYER` with
 * cached `visitorData` and explicit `X-YouTube-Client-*` headers, and populates
 * `DirectStreamCache` so downloads can run directly on `libaria2c.so`.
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
            name = "ANDROID_VR",
            version = "1.60.19",
            headerId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            extraClientFields = mapOf("androidSdkVersion" to 32)
        ),
        ClientSpec(
            name = "IOS",
            version = "19.45.4",
            headerId = "5",
            userAgent = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
            extraClientFields = mapOf("deviceModel" to "iPhone16,2", "osVersion" to "18.1.0.22B83")
        ),
        ClientSpec(
            name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            version = "2.0",
            headerId = "85",
            userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
            extraClientFields = emptyMap(),
            embedUrl = "https://www.youtube.com/"
        )
    )

    suspend fun extract(url: String): MediaInfo? = withContext(Dispatchers.IO) {
        val videoId = Ytdlp.youtubeId(url) ?: return@withContext null
        val visitor = getOrFetchVisitorData()
        for (client in CLIENTS) {
            val info = runCatching { fetchPlayer(videoId, url, client, visitor) }
                .onFailure { Diag.add("native-yt", "${client.name} error: ${it.javaClass.simpleName}: ${it.message}") }
                .getOrNull()
            if (info != null && info.hasFormats) return@withContext info
        }
        null
    }

    private fun getOrFetchVisitorData(): String? {
        val now = System.currentTimeMillis()
        cachedVisitorData?.let { if (now - visitorFetchedAt < 30 * 60 * 1000L) return it }
        return runCatching {
            val body = """{"context":{"client":{"clientName":"WEB","clientVersion":"2.20260101.00.00"}}}"""
            val conn = (URI(VISITOR_ENDPOINT).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 2000
                readTimeout = 2500
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode !in 200..299) return@runCatching null
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val vd = json.optJSONObject("responseContext")?.optString("visitorData")
                    ?.takeIf { it.isNotBlank() }
                if (vd != null) {
                    cachedVisitorData = vd
                    visitorFetchedAt = now
                }
                vd
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun fetchPlayer(videoId: String, sourceUrl: String, client: ClientSpec, visitorData: String?): MediaInfo? {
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

        val conn = (URI(ENDPOINT).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3000
            readTimeout = 4000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", client.userAgent)
            setRequestProperty("X-YouTube-Client-Name", client.headerId)
            setRequestProperty("X-YouTube-Client-Version", client.version)
            if (!visitorData.isNullOrBlank()) {
                setRequestProperty("X-Goog-Visitor-Id", visitorData)
            }
        }
        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                Diag.add("native-yt", "${client.name} http $code")
                return null
            }
            val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val playability = root.optJSONObject("playabilityStatus")
            val status = playability?.optString("status").orEmpty()
            if (status != "OK") {
                val reason = playability?.optString("reason").orEmpty()
                Diag.add("native-yt", "${client.name} status=$status $reason".trim())
                return null
            }
            parsePlayerJson(videoId, root, sourceUrl, client.userAgent)
        } finally {
            conn.disconnect()
        }
    }

    /** Pure JSON parser exposed for JVM unit tests and direct stream caching. */
    fun parsePlayerJson(
        videoId: String,
        root: JSONObject,
        sourceUrl: String? = null,
        userAgent: String = CLIENTS[0].userAgent
    ): MediaInfo? {
        val status = root.optJSONObject("playabilityStatus")?.optString("status")
        if (status != "OK") return null

        val details = root.optJSONObject("videoDetails") ?: return null
        if (details.optBoolean("isLiveContent", false)) return null

        val streaming = root.optJSONObject("streamingData") ?: return null
        val videos = LinkedHashMap<String, FormatRow>()
        val audios = LinkedHashMap<String, FormatRow>()
        val videoUrls = LinkedHashMap<String, Pair<String, String>>() // formatId -> (url, ext)
        val audioUrls = LinkedHashMap<String, Pair<String, String>>() // formatId -> (url, ext)
        var bestAudioUrl: String? = null
        var bestAudioScore = -1L

        fun parseArray(arr: JSONArray?, progressive: Boolean) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                val directUrl = f.optString("url")
                if (directUrl.isEmpty()) continue
                val itag = f.optInt("itag", 0)
                if (itag <= 0) continue
                val mime = f.optString("mimeType")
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
                        if (row.score > bestAudioScore && ext == "m4a") {
                            bestAudioScore = row.score
                            bestAudioUrl = directUrl
                        } else if (bestAudioUrl == null && row.score > bestAudioScore) {
                            bestAudioScore = row.score
                            bestAudioUrl = directUrl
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
            val headers = mapOf("User-Agent" to userAgent)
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
                    headers = headers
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
                    put("ext", if (r.kind == Kind.AUDIO) "m4a" else "mp4")
                    put("height", r.height); put("fps", r.fps)
                    put("vcodec", if (r.kind == Kind.VIDEO) "avc1" else "none")
                    put("acodec", if (r.kind == Kind.AUDIO || r.progressive) "mp4a" else "none")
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
