package com.mediahub.grabber

/** Read downloader-reported received bytes; sparse/preallocated file lengths are not throughput. */
object BenchmarkTelemetry {
    private val native = Regex("\\[sample]bytes=(\\d+)")
    private val aria = Regex("\\[#[0-9a-fA-F]+\\s+([0-9.]+)([KMGT]?i?B)/", RegexOption.IGNORE_CASE)
    fun bytes(line: String): Long? {
        native.find(line)?.groupValues?.get(1)?.toLongOrNull()?.let { return it }
        val match = aria.find(line) ?: return null
        val amount = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].uppercase(java.util.Locale.ROOT)
        val power = when (unit.first()) { 'K' -> 1; 'M' -> 2; 'G' -> 3; 'T' -> 4; else -> 0 }
        val base = if (unit.contains('I')) 1024.0 else 1000.0
        return (amount * Math.pow(base, power.toDouble())).toLong().coerceAtLeast(0)
    }
}
