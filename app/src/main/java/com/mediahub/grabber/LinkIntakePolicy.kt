package com.mediahub.grabber

object LinkIntakePolicy {
    private val sharedUrlPattern = Regex("https?://\\S+")

    fun extractUrl(text: String): String? =
        sharedUrlPattern.find(text)?.value

    fun looksLikeCollection(url: String): Boolean {
        val normalized = url.lowercase()
        return normalized.contains("list=") || normalized.contains("/playlist") ||
            normalized.contains("/sets/") || normalized.contains("/channel/") ||
            normalized.contains("/@") || normalized.contains("/user/") ||
            normalized.contains("/c/") ||
            Regex("/(videos|shorts|reels)/?$").containsMatchIn(normalized)
    }
}
