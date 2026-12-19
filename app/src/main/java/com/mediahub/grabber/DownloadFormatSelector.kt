package com.mediahub.grabber

/**
 * A picker row may contain a native YouTube itag captured by a different Innertube
 * client than the yt-dlp client used at download time. Keep the exact itag first,
 * but give yt-dlp a standards-based fallback so stale/unavailable itags do not
 * fail the entire download.
 */
object DownloadFormatSelector {
    private val numericItag = Regex("^\\d+(?:\\+.*)?(?:/.*)?$")
    private val heightLabel = Regex("(?:^|\\D)(\\d{3,4})p(?:\\D|$)", RegexOption.IGNORE_CASE)

    fun forYtDlp(job: Job): String {
        val selector = job.selector.trim()
        if (selector.isEmpty() || !numericItag.matches(selector)) return selector

        return when (job.kind) {
            Kind.AUDIO -> "$selector/ba/b"
            Kind.VIDEO -> {
                val height = heightLabel.find(job.qualityLabel)?.groupValues?.get(1)?.toIntOrNull()
                val fallback = if (height != null && height > 0) {
                    "bv*[height<=$height]+ba/b[height<=$height]/b"
                } else {
                    "bv*+ba/b"
                }
                "$selector/$fallback"
            }
            Kind.IMAGE -> selector
        }
    }
}
