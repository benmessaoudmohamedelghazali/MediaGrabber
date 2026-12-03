package com.mediahub.grabber

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** Event-driven refill: enqueue/completion can wake idle slots without waiting for other jobs. */
class DownloadScheduler {
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    fun wake() { wakeups.trySend(Unit) }

    suspend fun <T : Any> drain(
        parallel: Int,
        claim: () -> T?,
        hasQueued: () -> Boolean,
        ready: () -> Boolean = { true },
        onWaiting: () -> Unit = {},
        execute: suspend (T) -> Unit
    ) = coroutineScope {
        val active = AtomicInteger(0)
        val limit = parallel.coerceIn(1, 10)
        while (true) {
            val allowed = ready()
            if (allowed) {
                while (active.get() < limit) {
                    val item = claim() ?: break
                    active.incrementAndGet()
                    launch {
                        try { execute(item) }
                        finally { active.decrementAndGet(); wake() }
                    }
                }
            }
            if (active.get() == 0 && !hasQueued()) break
            if (!allowed && hasQueued()) {
                onWaiting()
                // Connectivity is not itself a queue event. Keep the existing Wi-Fi recheck.
                withTimeoutOrNull(4000) { wakeups.receive() }
            } else wakeups.receive()
        }
    }
}
