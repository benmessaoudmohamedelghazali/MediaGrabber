package com.mediahub.grabber.engine

import com.mediahub.grabber.Diag
import java.util.regex.Pattern

/**
 * PR 6: Enhanced playlist parsing and URL extraction.
 *
 * Handles various playlist formats (YouTube, SoundCloud, Spotify, etc.)
 * and extracts individual track URLs for batch processing.
 */
object PlaylistParser {

    /**
     * Detects if a URL is a playlist URL (vs single track).
     */
    fun isPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        return listOf(
            "list=",           // YouTube playlists
            "/playlist",       // YouTube, SoundCloud, Spotify
            "/album/",         // Spotify, Apple Music
            "/artist/",        // Spotify, Apple Music
            "playlist/",       // Generic
            "/sets/",          // SoundCloud
            "/collection/"     // Bandcamp
        ).any { lower.contains(it) }
    }

    /**
     * Extracts playlist ID from a URL if present.
     */
    fun extractPlaylistId(url: String): String? {
        // YouTube: ?list=PLxxxx
        val ytPattern = Pattern.compile("[?&]list=([a-zA-Z0-9_-]+)")
        ytPattern.matcher(url).let { matcher ->
            if (matcher.find()) return matcher.group(1)
        }

        // SoundCloud: /sets/playlist-name
        val scPattern = Pattern.compile("/sets/([a-zA-Z0-9_-]+)")
        scPattern.matcher(url).let { matcher ->
            if (matcher.find()) return matcher.group(1)
        }

        // Spotify: /playlist/xxxx
        val spPattern = Pattern.compile("/playlist/([a-zA-Z0-9]+)")
        spPattern.matcher(url).let { matcher ->
            if (matcher.find()) return matcher.group(1)
        }

        return null
    }

    /**
     * Estimates the number of tracks in a playlist URL based on platform hints.
     * Returns null if unknown.
     */
    fun estimateTrackCount(url: String): Int? {
        val lower = url.lowercase()
        
        // YouTube playlist IDs starting with "PL" are usually full playlists
        if (lower.contains("list=pl")) return null  // Unknown, let extractor figure it out
        
        // SoundCloud sets are usually small (< 50 tracks)
        if (lower.contains("/sets/")) return 20
        
        // Spotify playlists vary widely
        if (lower.contains("/playlist/")) return 50
        
        return null
    }

    /**
     * Normalizes a playlist URL by removing tracking parameters.
     */
    fun normalizePlaylistUrl(url: String): String {
        return url
            .replace(Regex("[?&]si=[a-zA-Z0-9_-]+"), "")  // Remove Spotify tracking
            .replace(Regex("[?&]utm_[a-z_]+=[a-zA-Z0-9_-]+"), "")  // Remove UTM params
            .replace(Regex("[?&]feature=[a-z_]+"), "")  // Remove YouTube feature param
            .trimEnd('?', '&')
    }

    /**
     * Validates a URL and returns a diagnostic message if invalid.
     */
    fun validateUrl(url: String): String? {
        if (url.isBlank()) return "URL is empty"
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return "URL must start with http:// or https://"
        }
        if (url.length > 2048) return "URL is too long (max 2048 chars)"
        
        // Check for common typos
        if (url.contains("youtu.be") && !url.contains("youtu.be/")) {
            return "Invalid YouTube short URL (missing /)"
        }
        
        return null  // Valid
    }

    /**
     * Extracts the platform name from a URL.
     */
    fun detectPlatform(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains("youtube.com") || lower.contains("youtu.be") -> "YouTube"
            lower.contains("soundcloud.com") -> "SoundCloud"
            lower.contains("spotify.com") -> "Spotify"
            lower.contains("vimeo.com") -> "Vimeo"
            lower.contains("twitter.com") || lower.contains("x.com") -> "Twitter/X"
            lower.contains("instagram.com") -> "Instagram"
            lower.contains("tiktok.com") -> "TikTok"
            lower.contains("facebook.com") || lower.contains("fb.watch") -> "Facebook"
            lower.contains("reddit.com") -> "Reddit"
            lower.contains("twitch.tv") -> "Twitch"
            lower.contains("dailymotion.com") -> "Dailymotion"
            lower.contains("bandcamp.com") -> "Bandcamp"
            lower.contains("apple.com") -> "Apple Music"
            else -> "Other"
        }
    }
}
