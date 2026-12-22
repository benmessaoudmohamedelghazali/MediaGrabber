package com.mediahub.grabber

import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException

/** Caller-owned kill switch. No process IDs or cancellation state are shared across screens. */
class MetadataRequest(private val destroy: (String) -> Unit = {
    YoutubeDL.getInstance().destroyProcessById(it)
}) {
    @Volatile var cancelled = false
        private set
    @Volatile private var activeId: String? = null

    @Volatile private var deadline = Long.MAX_VALUE
    fun startBudget(ms: Long) { deadline = System.nanoTime() + ms * 1_000_000 }
    fun remainingMs(): Long {
        if (cancelled) throw CancellationException("Metadata request cancelled")
        if (deadline == Long.MAX_VALUE) return Long.MAX_VALUE
        val remaining = (deadline - System.nanoTime()) / 1_000_000
        if (remaining <= 0) throw TimeoutException("Inspection budget exhausted")
        return remaining
    }

    fun cancel() {
        cancelled = true
        activeId?.let { runCatching { destroy(it) } }
    }

    suspend fun <T> execute(timeoutMs: Long, block: (String) -> T): T = withContext(Dispatchers.IO) {
        coroutineScope {
            check(activeId == null) { "A metadata request cannot run two processes at once" }
            currentCoroutineContext().ensureActive()
            if (cancelled) throw CancellationException("Metadata request cancelled")
            val id = "meta-${UUID.randomUUID()}"
            activeId = id
            val deadline = System.nanoTime() + minOf(timeoutMs, remainingMs()) * 1_000_000
            val caller = currentCoroutineContext()
            val watchdog = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                while (true) {
                    // Retry the targeted kill to close cancellation-before-process-registration races.
                    if (cancelled || !caller[kotlinx.coroutines.Job]!!.isActive || System.nanoTime() >= deadline) runCatching { destroy(id) }
                    delay(100)
                }
            }
            try {
                val result = block(id)
                caller.ensureActive()
                if (cancelled) throw CancellationException("Metadata request cancelled")
                if (System.nanoTime() >= deadline) throw TimeoutException("Metadata request timed out")
                result
            } finally {
                watchdog.cancel()
                activeId = null
                runCatching { destroy(id) }
            }
        }
    }
}
