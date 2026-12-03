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
}
