package com.mediahub.grabber

object EngineUpdatePolicy {
    const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
    const val INITIAL_RETRY_MS = 60L * 60 * 1000
    const val MAX_RETRY_MS = 24L * 60 * 60 * 1000

    fun shouldAttempt(nowMs: Long, lastSuccessMs: Long, retryAtMs: Long): Boolean =
        nowMs >= retryAtMs && nowMs - lastSuccessMs >= CHECK_INTERVAL_MS

    fun retryDelay(failures: Int): Long {
        val exponent = (failures.coerceAtLeast(1) - 1).coerceAtMost(30)
        val delay = INITIAL_RETRY_MS * (1L shl exponent)
        return delay.coerceAtMost(MAX_RETRY_MS)
    }

    fun retryAt(nowMs: Long, failures: Int): Long =
        nowMs + retryDelay(failures)
}
