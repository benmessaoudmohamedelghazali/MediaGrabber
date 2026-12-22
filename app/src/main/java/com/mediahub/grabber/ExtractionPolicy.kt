package com.mediahub.grabber

import java.net.URI
import java.net.URLDecoder

/** Pure request rules shared by real executions and regression tests. */
object ExtractionPolicy {
    private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com",
        "youtube-nocookie.com", "www.youtube-nocookie.com")
    private val idPattern = Regex("[A-Za-z0-9_-]{11}")

    private fun query(uri: URI): Map<String, String> = uri.rawQuery.orEmpty().split('&').mapNotNull {
        val pair = it.split('=', limit = 2)
        if (pair.size != 2) null else URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair[1], "UTF-8")
    }.toMap()

    fun youtubeId(url: String): String? = runCatching {
        val uri = URI(url.trim())
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.path.orEmpty().trim('/').split('/')
        val id = when {
            host == "youtu.be" || host == "www.youtu.be" -> path.singleOrNull()
            host in youtubeHosts && path.firstOrNull() == "watch" -> query(uri)["v"]
            host in youtubeHosts && path.size == 2 && path[0] in setOf("shorts", "live", "embed", "v") -> path[1]
            else -> null
        }
        id?.takeIf { idPattern.matches(it) }
    }.getOrNull()

    fun cacheKey(url: String): String {
        val trimmed = url.trim()
        val id = youtubeId(trimmed) ?: return trimmed
        // A collection request must not collide with a single-video request.
        val parameters = runCatching { query(URI(trimmed)) }.getOrDefault(emptyMap())
        if (parameters.containsKey("list")) return trimmed
        return "https://www.youtube.com/watch?v=$id"
    }

    fun cachedArgs(args: List<Pair<String, String>>, directory: String): List<Pair<String, String>> {
        require(directory.isNotBlank())
        return args.filterNot { it.first in setOf("--cache-dir", "--no-cache-dir", "--rm-cache-dir") } +
            ("--cache-dir" to directory)
    }

    /**
     * yt-dlp 2026.12.12 YouTube player client fallback used when fast Innertube resolution is not used.
     * `visionos` (`REQUIRE_JS_PLAYER = False`, no GVS PO-token policy override) serves clean H.264/avc1
     * MP4 + m4a adaptive formats and direct URLs without requiring a PO token or JS `n` transform.
     * (`android_vr` returns 403 since 2026-08 and `android_sdkless` no longer exists.)
     */
    const val YOUTUBE_EXTRACTOR_ARGS = "youtube:player_client=visionos"

    fun isYouTubeUrl(url: String): Boolean = runCatching {
        val uri = URI(url.trim())
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.rawUserInfo != null) return false
        val host = uri.host?.lowercase() ?: return false
        host in youtubeHosts || host == "youtu.be" || host == "www.youtu.be" || host.endsWith(".youtube.com")
    }.getOrDefault(false)

    fun youtubeExtractorArgs(url: String): String? =
        if (isYouTubeUrl(url)) YOUTUBE_EXTRACTOR_ARGS else null

    /**
     * Planner args are (flag, value) pairs (e.g. "--max-downloads" to "2").
     * yt-dlp's --max-downloads means "stop after downloading N files", so passing parallel-worker
     * count there aborts video+audio merges and playlists. -f and --extractor-args are added once
     * by the service, so strip duplicates/plan values here.
     */
    fun cleanDownloadArgs(args: List<Pair<String, String>>, youtube: Boolean): List<Pair<String, String>> =
        args.filter { (k, _) ->
            when {
                k == "--max-downloads" || k.startsWith("--max-downloads=") -> false
                k == "-f" || k == "--format" || k.startsWith("--format=") -> false
                youtube && (k == "--extractor-args" || k.startsWith("--extractor-args=")) -> false
                else -> true
            }
        }

    fun formatSelector(kind: Kind, selector: String, qualityLabel: String, compatibleFallback: Boolean): String {
        val s = selector.trim()
        val h = Regex("(?:^|[^0-9])([0-9]{3,4})p(?:[^0-9]|$)", RegexOption.IGNORE_CASE)
            .find(qualityLabel)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        if (compatibleFallback) {
            if (kind == Kind.AUDIO) return "ba[ext=m4a]/ba/b"
            if (kind != Kind.VIDEO) return s.ifBlank { "best" }
            return if (h != null) h264MergeChain(h) else BEST_H264_SELECTOR
        }
        return when (kind) {
            Kind.AUDIO -> when {
                s.isBlank() -> "ba[ext=m4a]/ba/b"
                s.all { it.isDigit() } -> "$s/ba[ext=m4a]/ba/b"
                else -> s
            }
            Kind.VIDEO -> when {
                s.isBlank() -> BEST_H264_SELECTOR
                s.all { it.isDigit() } && s != "18" && s != "22" -> "$s+bestaudio[ext=m4a]/$s+bestaudio"
                else -> s
            }
            Kind.IMAGE -> s.ifBlank { "best" }
        }
    }

    const val BEST_H264_SELECTOR =
        "bv*[vcodec^=avc1]+ba[ext=m4a]/bv*[vcodec^=avc1]+ba/b"

    fun h264MergeChain(height: Int): String =
        "bv*[vcodec^=avc1][height<=$height]+ba[ext=m4a]/bv*[vcodec^=avc1][height<=$height]+ba/" +
            "bv*[height<=$height]+ba/b[height<=$height]"
}
