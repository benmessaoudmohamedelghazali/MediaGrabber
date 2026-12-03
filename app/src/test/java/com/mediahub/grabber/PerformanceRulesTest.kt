package com.mediahub.grabber

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PerformanceRulesTest {
    @Test fun extractor_cache_has_one_explicit_private_destination() {
        val input = listOf("--no-cache-dir" to "", "--cache-dir" to "/old", "--rm-cache-dir" to "", "--retries" to "10")
        val result = ExtractionPolicy.cachedArgs(input, "/private/cache/extractor")
        assertEquals(1, result.count { it.first == "--cache-dir" })
        assertTrue(result.contains("--cache-dir" to "/private/cache/extractor"))
        assertFalse(result.any { it.first in setOf("--no-cache-dir", "--rm-cache-dir") })
        assertTrue(result.contains("--retries" to "10"))
        assertEquals(result, ExtractionPolicy.cachedArgs(result, "/private/cache/extractor"))
    }

    @Test fun youtube_aliases_share_compact_quality_cache() {
        val id = "abcdefghijk"
        val expected = "https://www.youtube.com/watch?v=$id"
        for (url in listOf("https://youtu.be/$id?si=abc", "https://music.youtube.com/watch?v=$id&t=8",
            "https://www.youtube.com/shorts/$id", "https://youtube.com/embed/$id")) {
            assertEquals(expected, ExtractionPolicy.cacheKey(url))
        }
    }

    @Test fun signed_urls_and_collection_context_do_not_collide() {
        for (url in listOf("https://example.org/media?t=signature&si=required#part",
            "https://youtube.com/watch?v=abcdefghijk&list=PLabc")) assertEquals(url, ExtractionPolicy.cacheKey(url))
    }

    @Test fun youtube_detection_requires_real_host_and_complete_id() {
        for (url in listOf("https://evil.example/watch?v=abcdefghijk", "https://youtube.com.evil.example/watch?v=abcdefghijk",
            "https://youtu.be/abcdefghijkl", "file:///shorts/abcdefghijk", "https://user@youtube.com/watch?v=abcdefghijk")) {
            assertNull(ExtractionPolicy.youtubeId(url))
        }
    }

    @Test fun metadata_plan_keeps_js_available_without_disabling_reusable_cache() {
        val args = Native.buildInfoPlan(false, allowJs = true).args
        assertFalse(args.any { it.first in setOf("--no-js-runtimes", "--no-cache-dir") })
        assertTrue(args.contains("--no-check-formats" to ""))
        assertTrue(args.contains("--no-playlist" to ""))
    }

    @Test fun download_plan_does_not_offer_missing_token_formats() {
        for (guard in listOf(true, false)) {
            val args = Native.buildPlan(Kind.VIDEO, "", 0, false, false, null, true, true,
                aria2Path = "/private/libaria2c.so", avoidThrottling = guard).args
            assertFalse(args.any { it.second.contains("missing_pot") })
            assertTrue(args.contains("--continue" to ""))
            assertTrue(args.contains("--retries" to "10"))
        }
    }

    @Test fun idle_slot_starts_new_work_while_another_download_is_blocked() = runBlocking {
        withTimeout(5000) {
            val queue = ArrayDeque(listOf("slow", "fast"))
            val scheduler = DownloadScheduler()
            val slowGate = CompletableDeferred<Unit>()
            val fastDone = CompletableDeferred<Unit>()
            val newStarted = CompletableDeferred<Unit>()
            val run = launch {
                scheduler.drain(2, { queue.removeFirstOrNull() }, { queue.isNotEmpty() }) { item ->
                    when (item) {
                        "slow" -> slowGate.await()
                        "fast" -> fastDone.complete(Unit)
                        "new" -> newStarted.complete(Unit)
                    }
                }
            }
            fastDone.await()
            queue.addLast("new")
            scheduler.wake()
            newStarted.await() // Must happen before slowGate is released.
            assertFalse(slowGate.isCompleted)
            slowGate.complete(Unit)
            run.join()
        }
    }

    @Test fun scheduler_bounds_active_processes_and_finishes_all_jobs() = runBlocking {
        withTimeout(5000) {
            val queue = ArrayDeque((1..30).toList())
            val active = AtomicInteger(0)
            val peak = AtomicInteger(0)
            val finished = AtomicInteger(0)
            DownloadScheduler().drain(3, { queue.removeFirstOrNull() }, { queue.isNotEmpty() }) {
                val n = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, n) }
                delay(5)
                active.decrementAndGet()
                finished.incrementAndGet()
            }
            assertEquals(3, peak.get())
            assertEquals(30, finished.get())
        }
    }

    @Test fun wifi_gating_wakes_without_waiting_for_poll_timeout() = runBlocking {
        withTimeout(5000) {
            var allowed = false
            var queued = true
            val scheduler = DownloadScheduler()
            val waiting = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            val task = launch {
                scheduler.drain(1, { if (queued) { queued = false; 1 } else null }, { queued },
                    ready = { allowed }, onWaiting = { waiting.complete(Unit) }) { finished.complete(Unit) }
            }
            waiting.await()
            assertTrue(queued)
            allowed = true
            scheduler.wake()
            finished.await()
            task.join()
        }
    }

    @Test fun scheduler_cancellation_cancels_active_children() = runBlocking {
        withTimeout(5000) {
            var queued = true
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val task = launch {
                DownloadScheduler().drain(1, { if (queued) { queued = false; 1 } else null }, { queued }) {
                    try { started.complete(Unit); awaitCancellation() }
                    finally { stopped.complete(Unit) }
                }
            }
            started.await()
            task.cancelAndJoin()
            assertTrue(stopped.isCompleted)
        }
    }
}
