package com.mediahub.grabber

/**
 * A picker row may contain a native YouTube itag captured by a different Innertube
 * client than the yt-dlp client used at download time. Keep the exact itag first,
 * but provide both an inline fallback and a clean semantic fallback for a retry.
 */
object DownloadFormatSelector {
    private val numericItag = Regex("^\\d+(?:\\+.*)?(?:/.*)?$")
    private val heightLabel = Regex("(?:^|\\D)(\\d{3,4})p(?:\\D|$)", RegexOption.IGNORE_CASE)

    private fun selectedHeight(job: Job): Int? =
        heightLabel.find(job.qualityLabel)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

    fun forYtDlp(job: Job): String {
        val selector = job.selector.trim()
        if (selector.isEmpty() || !numericItag.matches(selector)) return selector

        return when (job.kind) {
            Kind.AUDIO -> "$selector/ba/b"
            Kind.VIDEO -> "$selector/${compatibleFallback(job)}"
            Kind.IMAGE -> selector
        }
    }

    /**
     * A second attempt after yt-dlp explicitly rejects the chosen itag. This drops
     * extractor-specific IDs while preserving the user's selected maximum height.
     */
    fun compatibleFallback(job: Job): String = when (job.kind) {
        Kind.AUDIO -> "ba/b"
        Kind.VIDEO -> selectedHeight(job)?.let { height ->
            "bv*[height<=$height]+ba/b[height<=$height]/b"
        } ?: "bv*+ba/b"
        Kind.IMAGE -> "best"
    }
}
