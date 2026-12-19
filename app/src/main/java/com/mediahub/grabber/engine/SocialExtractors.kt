package com.mediahub.grabber.engine

import com.mediahub.grabber.Diag
import com.mediahub.grabber.FormatRow
import com.mediahub.grabber.Kind
import com.mediahub.grabber.MediaInfo
import com.mediahub.grabber.Ytdlp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

/**
 * Pure-Kotlin fast social media extractors (~250-700 ms, zero CPython startup).
 *
 * Covers TikTok, X/Twitter, Reddit, and public Instagram/Facebook pages,
 * caching direct stream URLs in `DirectStreamCache` for instant `aria2c` downloads.
 * Falls back cleanly to `yt-dlp` on private/cookie-gated or unsupported pages.
 */
object SocialExtractors {

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val TWITTER_STATUS_RE = Regex("""(?:twitter\.com|x\.com)/[^/]+/status/(\d+)""", RegexOption.IGNORE_CASE)
    private val TIKTOK_REHYDRATE_RE = Regex(
        """<script[^>]*id="__UNIVERSAL_DATA_FOR_REHYDRATION__"[^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val OG_VIDEO_RE = Regex("""<meta[^>]+property=["']og:video(?::secure_url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val OG_TITLE_RE = Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val OG_IMAGE_RE = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    suspend fun extract(url: String, timeoutMs: Long = 5_000, cancelled: () -> Boolean = { false }): MediaInfo? = NativeHttp.budget(timeoutMs, cancelled) {
        val host = runCatching { URI(url.trim()).host?.lowercase().orEmpty() }.getOrDefault("")
        if (host.isEmpty()) return@budget null
        runCatching {
            when {
                host == "x.com" || host.endsWith(".x.com") || host == "twitter.com" || host.endsWith(".twitter.com") ->
                    extractTwitter(url)
                host == "tiktok.com" || host.endsWith(".tiktok.com") ->
                    extractTikTok(url)
                host == "reddit.com" || host.endsWith(".reddit.com") || host == "redd.it" ->
                    extractReddit(url)
                host == "instagram.com" || host.endsWith(".instagram.com") ||
                    host == "facebook.com" || host.endsWith(".facebook.com") || host == "fb.watch" ->
                    extractOpenGraph(url)
                else -> null
            }
        }.onFailure {
            Diag.add("native-social", "$host error: ${it.javaClass.simpleName}")
        }.getOrNull()
    }

    private fun extractTwitter(url: String): MediaInfo? {
        val id = TWITTER_STATUS_RE.find(url)?.groupValues?.get(1) ?: return null
        val resp = httpGet("https://api.fxtwitter.com/status/$id", mapOf("Accept" to "application/json")) ?: return null
        return parseFxTwitterJson(url, JSONObject(resp))
    }

    fun parseFxTwitterJson(sourceUrl: String, root: JSONObject): MediaInfo? {
        val tweet = root.optJSONObject("tweet") ?: return null
        val media = tweet.optJSONObject("media") ?: return null
        val videosArr = media.optJSONArray("videos") ?: return null
        if (videosArr.length() == 0) return null
        val v = videosArr.getJSONObject(0)
        val formats = v.optJSONArray("formats")
        val rows = ArrayList<FormatRow>()
        val candidates = ArrayList<DirectStreamCache.StreamCandidate>()
        if (formats != null) {
            for (i in 0 until formats.length()) {
                val f = formats.getJSONObject(i)
                val fUrl = f.optString("url")
                if (!fUrl.startsWith("http") || !f.optString("container").equals("mp4", ignoreCase = true)) continue
                val bitrate = f.optLong("bitrate", 0L)
                val h = f.optInt("height", 0).let { if (it > 0) it else guessHeightFromUrl(fUrl) }
                val fid = "mp4-${h}p-$i"
                rows += FormatRow(
                    kind = Kind.VIDEO,
                    formatId = fid,
                    label = if (h > 0) Ytdlp.resLabel(h) else "MP4",
                    sub = if (bitrate > 0) "${bitrate / 1000}kbps  ·  mp4  ·  video+audio" else "mp4  ·  video+audio",
                    size = 0L,
                    height = h,
                    fps = 30,
                    progressive = true,
                    score = 1_000_000L + bitrate / 1000L
                )
                candidates += DirectStreamCache.StreamCandidate(
                    formatId = fid, kind = Kind.VIDEO, height = h, progressive = true,
                    videoUrl = fUrl, audioUrl = null, ext = "mp4"
                )
            }
        }
        val fallbackUrl = v.optString("url")
        if (rows.isEmpty() && fallbackUrl.startsWith("http")) {
            rows += FormatRow(Kind.VIDEO, "best-mp4", "Best", "mp4  ·  video+audio", 0L, 720, 30, true, 1_000_000L)
            candidates += DirectStreamCache.StreamCandidate("best-mp4", Kind.VIDEO, 720, true, fallbackUrl, null, "mp4")
        }
        if (rows.isEmpty()) return null
        val title = tweet.optString("text").ifBlank { "X video" }.take(120)
        val author = tweet.optJSONObject("author")?.optString("screen_name").orEmpty().ifBlank { "X" }
        val thumb = v.optString("thumbnail_url").takeIf { it.startsWith("http") }
        DirectStreamCache.put(sourceUrl, title, candidates)
        return MediaInfo.quick(title, author, thumb, rows.sortedByDescending { it.score }, emptyList())
    }

    private fun extractTikTok(url: String): MediaInfo? {
        val html = httpGet(url, mapOf("User-Agent" to MOBILE_UA)) ?: return null
        return parseTikTokHtml(url, html)
    }

    fun parseTikTokHtml(sourceUrl: String, html: String): MediaInfo? {
        val jsonText = TIKTOK_REHYDRATE_RE.find(html)?.groupValues?.get(1) ?: return null
        val root = JSONObject(jsonText)
        val scope = root.optJSONObject("__DEFAULT_SCOPE__") ?: return null
        val item = scope.optJSONObject("webapp.video-detail")
            ?.optJSONObject("itemInfo")
            ?.optJSONObject("itemStruct") ?: return null
        val video = item.optJSONObject("video") ?: return null
        val playUrl = video.optString("playAddr").ifEmpty { video.optString("downloadAddr") }
        if (!playUrl.startsWith("http")) return null

        val h = video.optInt("height", 720)
        val size = video.optString("size").toLongOrNull() ?: 0L
        val title = item.optString("desc").ifBlank { "TikTok video" }.take(120)
        val author = item.optJSONObject("author")?.optString("uniqueId").orEmpty().ifBlank { "TikTok" }
        val thumb = video.optString("cover").takeIf { it.startsWith("http") }

        val headers = mapOf("User-Agent" to MOBILE_UA, "Referer" to "https://www.tiktok.com/")
        val vRow = FormatRow(Kind.VIDEO, "tiktok-mp4", Ytdlp.resLabel(h), "mp4  ·  video+audio", size, h, 30, true, 1_000_000L)
        val candidates = mutableListOf(
            DirectStreamCache.StreamCandidate("tiktok-mp4", Kind.VIDEO, h, true, playUrl, null, "mp4", headers)
        )
        val musicUrl = item.optJSONObject("music")?.optString("playUrl").orEmpty()
        val aRows = if (musicUrl.startsWith("http")) {
            candidates += DirectStreamCache.StreamCandidate("tiktok-audio", Kind.AUDIO, 0, true, musicUrl, null, "mp3", headers)
            listOf(FormatRow(Kind.AUDIO, "tiktok-audio", "Original audio", "mp3", 0L, 0, 0, true, 128L))
        } else emptyList()

        DirectStreamCache.put(sourceUrl, title, candidates)
        return MediaInfo.quick(title, author, thumb, listOf(vRow), aRows)
    }

    private fun extractReddit(url: String): MediaInfo? {
        val clean = url.substringBefore('?').trimEnd('/')
        val jsonUrl = if (clean.endsWith(".json")) clean else "$clean.json"
        val text = httpGet(jsonUrl, mapOf("User-Agent" to "MediaGrabber/3.3 Android")) ?: return null
        return parseRedditJson(url, text)
    }

    fun parseRedditJson(sourceUrl: String, jsonText: String): MediaInfo? {
        val arr = org.json.JSONArray(jsonText)
        val post = arr.optJSONObject(0)
            ?.optJSONObject("data")
            ?.optJSONArray("children")
            ?.optJSONObject(0)
            ?.optJSONObject("data") ?: return null
        val redditVideo = post.optJSONObject("secure_media")?.optJSONObject("reddit_video")
            ?: post.optJSONObject("media")?.optJSONObject("reddit_video") ?: return null
        val fallbackUrl = redditVideo.optString("fallback_url").substringBefore('?')
        if (!fallbackUrl.startsWith("http")) return null
        val h = redditVideo.optInt("height", 720)
        val hasAudio = !redditVideo.optBoolean("is_gif", false)
        val audioUrl = if (hasAudio) fallbackUrl.substringBeforeLast('/') + "/DASH_audio.mp4" else null
        val title = post.optString("title").ifBlank { "Reddit video" }.take(120)
        val author = post.optString("author").ifBlank { "Reddit" }
        val thumb = post.optString("thumbnail").takeIf { it.startsWith("http") }

        val row = FormatRow(
            Kind.VIDEO, "reddit-mp4", Ytdlp.resLabel(h),
            if (hasAudio) "mp4  ·  merged" else "mp4  ·  video only",
            0L, h, 30, !hasAudio, 500_000L + h
        )
        DirectStreamCache.put(
            sourceUrl, title,
            listOf(DirectStreamCache.StreamCandidate("reddit-mp4", Kind.VIDEO, h, !hasAudio, fallbackUrl, audioUrl, "mp4"))
        )
        return MediaInfo.quick(title, author, thumb, listOf(row), emptyList())
    }

    private fun extractOpenGraph(url: String): MediaInfo? {
        // This public-page probe deliberately does not forward WebView session cookies.
        // NativeHttp rejects account cookies for third-party hosts, and public metadata
        // should not depend on or expose a logged-in browser session.
        val pageHeaders = mapOf("User-Agent" to MOBILE_UA)
        val html = httpGet(url, pageHeaders) ?: return null
        val videoUrl = OG_VIDEO_RE.find(html)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return null
        if (!videoUrl.startsWith("http")) return null
        val title = OG_TITLE_RE.find(html)?.groupValues?.get(1)?.replace("&amp;", "&")?.ifBlank { "Social video" } ?: "Social video"
        val thumb = OG_IMAGE_RE.find(html)?.groupValues?.get(1)?.replace("&amp;", "&")
        val referer = runCatching {
            URI(url).let { "${it.scheme}://${it.host}/" }
        }.getOrDefault("https://www.instagram.com/")
        val streamHeaders = mapOf("User-Agent" to MOBILE_UA, "Referer" to referer)
        val estimatedBytes = NativeHttp.contentLength(videoUrl, streamHeaders)
        val sizeText = if (estimatedBytes > 0) "mp4  ·  video+audio  ·  size from server" else "mp4  ·  video+audio  ·  size unavailable"
        val row = FormatRow(Kind.VIDEO, "og-mp4", "Best", sizeText, estimatedBytes, 720, 30, true, 1_000_000L)
        DirectStreamCache.put(
            url, title,
            listOf(DirectStreamCache.StreamCandidate("og-mp4", Kind.VIDEO, 720, true, videoUrl, null, "mp4", streamHeaders))
        )
        return MediaInfo.quick(title, "Web", thumb, listOf(row), emptyList())
    }

    private fun guessHeightFromUrl(url: String): Int {
        val m = Regex("""/(\d{3,4})x(\d{3,4})/""").find(url) ?: return 0
        val w = m.groupValues[1].toIntOrNull() ?: 0
        val h = m.groupValues[2].toIntOrNull() ?: 0
        return minOf(w, h)
    }

    private fun httpGet(url: String, headers: Map<String, String>): String? {
        return NativeHttp.request(url, headers)
    }
}
