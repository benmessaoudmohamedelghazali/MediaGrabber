package com.mediahub.grabber.engine

import com.mediahub.grabber.FormatRow
import com.mediahub.grabber.Kind
import com.mediahub.grabber.MediaInfo
import com.mediahub.grabber.Ytdlp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/**
 * Lightweight, zero-Python metadata probe.
 *
 * Gives PickActivity real titles, creator names, platform badges, and
 * thumbnails in ~150-350 ms via public oEmbed / OpenGraph headers while
 * yt-dlp resolves the full format ladder in the background.
 */
object FastMetaProbe {

    enum class Platform(val displayName: String, val badgeHex: Long) {
        YOUTUBE("YouTube", 0xFFFF4B4B),
        TIKTOK("TikTok", 0xFF25F4EE),
        INSTAGRAM("Instagram", 0xFFE1306C),
        X_TWITTER("X / Twitter", 0xFFE8EDF7),
        FACEBOOK("Facebook", 0xFF3B82F6),
        REDDIT("Reddit", 0xFFFF5722),
        VIMEO("Vimeo", 0xFF1AB7EA),
        SOUNDCLOUD("SoundCloud", 0xFFFF7700),
        TWITCH("Twitch", 0xFF9146FF),
        DIRECT("Direct Stream", 0xFF34D399),
        GENERIC("Web Media", 0xFF4F8CFF)
    }

    data class ProbeResult(
        val platform: Platform,
        val title: String?,
        val author: String?,
        val thumbnail: String?
    )

    private val DIRECT_EXTS = listOf(".mp4", ".mp3", ".m4a", ".webm", ".opus", ".flac", ".mkv", ".mov")

    fun isDirectStream(url: String): Boolean {
        val path = runCatching { URI(url.trim()).path.orEmpty().lowercase() }.getOrDefault("")
        return DIRECT_EXTS.any { path.endsWith(it) }
    }

    fun detectPlatform(url: String): Platform {
        if (isDirectStream(url)) return Platform.DIRECT
        val host = runCatching { URI(url.trim()).host.orEmpty().lowercase() }.getOrDefault("")
        return when {
            host.contains("youtu.be") || host.contains("youtube.com") -> Platform.YOUTUBE
            host.contains("tiktok.com") -> Platform.TIKTOK
            host.contains("instagram.com") -> Platform.INSTAGRAM
            host.contains("twitter.com") || host == "x.com" || host.endsWith(".x.com") -> Platform.X_TWITTER
            host.contains("facebook.com") || host.contains("fb.watch") -> Platform.FACEBOOK
            host.contains("reddit.com") || host.contains("redd.it") -> Platform.REDDIT
            host.contains("vimeo.com") -> Platform.VIMEO
            host.contains("soundcloud.com") -> Platform.SOUNDCLOUD
            host.contains("twitch.tv") -> Platform.TWITCH
            else -> Platform.GENERIC
        }
    }

    /**
     * Fetches lightweight title/author/thumbnail in <1.8s without starting CPython.
     */
    suspend fun probe(url: String): ProbeResult? = withContext(Dispatchers.IO) {
        val platform = detectPlatform(url)
        val encoded = runCatching { URLEncoder.encode(url.trim(), "UTF-8") }.getOrNull() ?: return@withContext null

        val oembedEndpoint = when (platform) {
            Platform.YOUTUBE -> "https://www.youtube.com/oembed?url=$encoded&format=json"
            Platform.TIKTOK -> "https://www.tiktok.com/oembed?url=$encoded"
            Platform.VIMEO -> "https://vimeo.com/api/oembed.json?url=$encoded"
            Platform.SOUNDCLOUD -> "https://soundcloud.com/oembed?format=json&url=$encoded"
            else -> null
        }

        if (oembedEndpoint != null) {
            fetchOembed(oembedEndpoint, platform)?.let { return@withContext it }
        }

        // OpenGraph fallback for Instagram, Facebook, Reddit, X, or generic links
        if (platform != Platform.DIRECT) {
            fetchOpenGraph(url.trim(), platform)?.let { return@withContext it }
        }

        null
    }

    private fun fetchOembed(endpoint: String, platform: Platform): ProbeResult? = runCatching {
        val conn = (URI(endpoint).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 1600
            readTimeout = 1800
            setRequestProperty("User-Agent", "MediaGrabber/2.0")
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val title = json.optString("title").takeIf { it.isNotBlank() }
            val author = json.optString("author_name").takeIf { it.isNotBlank() }
            val thumb = json.optString("thumbnail_url").takeIf { it.startsWith("http") }
            if (title == null && thumb == null) null
            else ProbeResult(platform, title, author, thumb)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun fetchOpenGraph(url: String, platform: Platform): ProbeResult? = runCatching {
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 1600
            readTimeout = 1800
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
            )
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            // Read only the first 48 KB (<head>) for speed.
            val buf = CharArray(49152)
            val n = conn.inputStream.bufferedReader().use { it.read(buf, 0, buf.size) }
            if (n <= 0) return@runCatching null
            val html = String(buf, 0, n)
            val title = extractMeta(html, "og:title") ?: extractTitle(html)
            val image = extractMeta(html, "og:image")
            val site = extractMeta(html, "og:site_name")
            if (title == null && image == null) null
            else ProbeResult(platform, title, site, image)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun extractMeta(html: String, prop: String): String? {
        val r1 = Regex("""<meta[^>]+(?:property|name)=["']$prop["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val r2 = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$prop["']""", RegexOption.IGNORE_CASE)
        val raw = r1.find(html)?.groupValues?.get(1) ?: r2.find(html)?.groupValues?.get(1) ?: return null
        return decodeHtml(raw).trim().takeIf { it.isNotEmpty() }
    }

    private fun extractTitle(html: String): String? {
        val m = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)
        return m?.groupValues?.get(1)?.let { decodeHtml(it).trim() }?.takeIf { it.isNotEmpty() }
    }

    private fun decodeHtml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")

    fun quickInfoWithPlatform(url: String): MediaInfo {
        val base = Ytdlp.quickInfo(url)
        val platform = detectPlatform(url)
        val cleanTitle = if (platform == Platform.DIRECT) {
            runCatching { URI(url).path.substringAfterLast('/').ifBlank { "Direct media file" } }.getOrDefault("Direct media file")
        } else {
            base.title
        }
        return MediaInfo.quick(
            title = cleanTitle,
            uploader = base.uploader,
            thumbnail = base.thumbnail,
            videos = base.videos,
            audios = base.audios,
            images = base.images
        )
    }
}
