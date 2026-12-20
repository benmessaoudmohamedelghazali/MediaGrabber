package com.mediahub.grabber.domain.intake

import java.net.IDN
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * A validated media link plus the routing hints shared by every link-entry surface.
 * This type has no Android/UI dependency so callers can validate before starting
 * network work, and the rules can be exercised by local JVM tests.
 */
data class MediaLinkRequest internal constructor(
    val url: String,
    /** ASCII, lowercase host with any port removed. IPv6 literals are returned without brackets. */
    val host: String,
    val destination: Destination,
    val isCollection: Boolean,
    /** True for a video-shaped YouTube URL, including one carrying a playlist query. */
    val isVideoPage: Boolean
) : java.io.Serializable {
    enum class Destination { PICKER, PLAYLIST }

    val isPlaylist: Boolean get() = destination == Destination.PLAYLIST
}

/**
 * The shared URL intake policy for share, paste, browser, notification and WebView entry points.
 * Only absolute HTTP(S) URLs with a host are accepted; credentials in the authority are rejected.
 */
object LinkIntake {
    const val MAX_URL_LENGTH = 16_384

    private val urlPattern = Regex("""(?i)\bhttps?://[^\s<>"']+""")
    private val youtubeHosts = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com",
        "youtube-nocookie.com", "www.youtube-nocookie.com"
    )
    private val shortVideoHosts = setOf("youtu.be", "www.youtu.be")
    private val youtubeVideoPaths = setOf("shorts", "live", "embed", "v")
    private val collectionSegments = setOf("channel", "user", "c")
    private val playlistEndSegments = setOf("videos", "shorts", "streams")

    /** Parse one URL value. Text containing surrounding prose is intentionally not accepted here. */
    fun parse(rawUrl: String?): MediaLinkRequest? {
        val raw = rawUrl?.trim() ?: return null
        if (raw.isEmpty() || raw.length > MAX_URL_LENGTH) return null
        val candidate = trimSentencePunctuation(raw)
        if (candidate.isEmpty()) return null

        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.rawUserInfo != null) return null

        val host = authorityHost(uri) ?: return null
        val pathSegments = uri.rawPath.orEmpty()
            .split('/')
            .filter { it.isNotEmpty() }
            .map { decodeComponent(it).lowercase(Locale.ROOT) }
        val query = queryParameters(uri.rawQuery)
        val isVideoPage = isYoutubeVideoPage(host, pathSegments, query)

        val hasPlaylistQuery = query["list"].orEmpty().any { it.isNotBlank() }
        val hasCreatorPath = pathSegments.indices.any { index ->
            pathSegments[index] in collectionSegments && index + 1 < pathSegments.size
        } || pathSegments.any { it.startsWith("@") }
        val hasPlaylistPath = "playlist" in pathSegments || hasCreatorPath ||
            pathSegments.lastOrNull()?.let { it in playlistEndSegments } == true
        val hasOtherCollectionPath = pathSegments.indices.any { index ->
            pathSegments[index] == "sets" && index + 1 < pathSegments.size
        } || pathSegments.lastOrNull() == "reels"

        // A video selected from a playlist remains one video; its `list=` query must
        // never silently turn the default picker action into a whole-playlist download.
        val isCollection = !isVideoPage && (hasPlaylistQuery || hasPlaylistPath || hasOtherCollectionPath)
        val isPlaylist = !isVideoPage && (hasPlaylistQuery || hasPlaylistPath)

        return MediaLinkRequest(
            url = candidate,
            host = host,
            destination = if (isPlaylist) MediaLinkRequest.Destination.PLAYLIST
                else MediaLinkRequest.Destination.PICKER,
            isCollection = isCollection,
            isVideoPage = isVideoPage
        )
    }

    /** Find the first valid HTTP(S) URL in free-form share/clipboard text. */
    fun extract(text: String?): MediaLinkRequest? {
        if (text.isNullOrBlank()) return null
        for (match in urlPattern.findAll(text)) {
            parse(match.value)?.let { return it }
        }
        return null
    }

    private fun authorityHost(uri: URI): String? {
        val authority = uri.rawAuthority ?: return null
        if (authority.isEmpty() || authority.contains('@')) return null

        val rawHost: String
        val rawPort: String?
        if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            if (end <= 1) return null
            rawHost = authority.substring(1, end)
            val suffix = authority.substring(end + 1)
            rawPort = when {
                suffix.isEmpty() -> null
                suffix.startsWith(":") && suffix.length > 1 -> suffix.substring(1)
                else -> return null
            }
            // URI has already validated the bracketed IP-literal syntax.
            if (':' !in rawHost) return null
            if (!validPort(rawPort)) return null
            return rawHost.lowercase(Locale.ROOT)
        }

        val colon = authority.lastIndexOf(':')
        if (colon >= 0) {
            // Unbracketed IPv6 authorities and empty/non-numeric ports are invalid.
            if (authority.indexOf(':') != colon || colon == authority.lastIndex) return null
            rawHost = authority.substring(0, colon)
            rawPort = authority.substring(colon + 1)
        } else {
            rawHost = authority
            rawPort = null
        }
        if (rawHost.isBlank() || !validPort(rawPort)) return null

        val asciiHost = runCatching {
            IDN.toASCII(rawHost, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
        }.getOrNull() ?: return null
        return asciiHost.removeSuffix(".").takeIf { it.isNotBlank() && it.length <= 253 }
    }

    private fun validPort(port: String?): Boolean {
        if (port == null) return true
        if (port.isEmpty() || port.any { it !in '0'..'9' }) return false
        val value = port.toIntOrNull() ?: return false
        return value in 1..65_535
    }

    private fun queryParameters(rawQuery: String?): Map<String, List<String>> {
        val pairs = rawQuery.orEmpty()
            .split('&')
            .mapNotNull { part ->
                if (part.isEmpty()) return@mapNotNull null
                val equals = part.indexOf('=')
                val rawKey = if (equals < 0) part else part.substring(0, equals)
                val rawValue = if (equals < 0) "" else part.substring(equals + 1)
                val key = decodeComponent(rawKey).lowercase(Locale.ROOT)
                key to decodeComponent(rawValue)
            }
        return pairs.groupBy({ it.first }, { it.second })
    }

    private fun decodeComponent(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)

    private fun isYoutubeVideoPage(
        host: String,
        pathSegments: List<String>,
        query: Map<String, List<String>>
    ): Boolean {
        if (host in shortVideoHosts) return pathSegments.size == 1
        if (host !in youtubeHosts) return false

        val first = pathSegments.firstOrNull()
        return (first == "watch" && "v" in query) ||
            (pathSegments.size == 2 && first != null && first in youtubeVideoPaths)
    }

    /** Remove prose punctuation while preserving balanced parentheses in URL paths. */
    private fun trimSentencePunctuation(value: String): String {
        var end = value.length
        var parenBalance = value.count { it == '(' } - value.count { it == ')' }
        var bracketBalance = value.count { it == '[' } - value.count { it == ']' }
        var braceBalance = value.count { it == '{' } - value.count { it == '}' }
        while (end > 0) {
            val last = value[end - 1]
            val strip = when (last) {
                '.', ',', ';', '!' -> true
                ')' -> (parenBalance < 0).also { if (it) parenBalance++ }
                ']' -> (bracketBalance < 0).also { if (it) bracketBalance++ }
                '}' -> (braceBalance < 0).also { if (it) braceBalance++ }
                else -> false
            }
            if (!strip) break
            end--
        }
        return value.substring(0, end)
    }
}
