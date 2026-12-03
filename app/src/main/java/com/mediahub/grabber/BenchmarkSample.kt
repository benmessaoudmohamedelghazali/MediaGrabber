package com.mediahub.grabber

/** Observes actual downloaded payload, not aria2's potentially preallocated destination. */
class BenchmarkSample(private val targetBytes: Long) {
    private var firstByteMs: Long? = null
    private var lastBytes = 0L
    private var sampledBytes = 0L
    private var sampledMs = 0L
    private var sampleComplete = false
    private var expired = false

    @Synchronized fun observe(bytes: Long, elapsedMs: Long): Boolean {
        if (sampleComplete || expired) return true
        if (bytes > 0 && firstByteMs == null) firstByteMs = elapsedMs
        lastBytes = maxOf(lastBytes, bytes)
        val first = firstByteMs
        if (first != null && (bytes >= targetBytes || elapsedMs - first >= 8_000)) {
            sampledBytes = bytes
            // Includes extraction/startup cost, consistently for both engines.
            sampledMs = elapsedMs.coerceAtLeast(1)
            sampleComplete = true
        }
        if (elapsedMs >= 40_000 && !sampleComplete) expired = true
        return sampleComplete || expired
    }

    @Synchronized fun bps(exitedSuccessfully: Boolean, elapsedMs: Long): Long = when {
        expired -> 0
        sampleComplete && sampledBytes > 0 -> sampledBytes * 1000 / sampledMs
        exitedSuccessfully && lastBytes > 0 -> lastBytes * 1000 / elapsedMs.coerceAtLeast(1)
        else -> 0
    }
}
