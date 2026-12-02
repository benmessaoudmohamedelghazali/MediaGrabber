package com.mediahub.grabber

object DownloadTelemetry {
    private val speedPattern = Regex("""\bat\s+(\d+(?:\.\d+)?\s*(?:[KMGT]i?)?B/s)\b""", RegexOption.IGNORE_CASE)
    fun speed(line: String): String = speedPattern.find(line)?.groupValues?.get(1)?.replace(" ", "") ?: ""
}
