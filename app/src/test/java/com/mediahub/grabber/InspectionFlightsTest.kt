package com.mediahub.grabber

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class InspectionFlightsTest {
    @Test fun simultaneous_consumers_share_only_one_extraction() = runBlocking {
        val p = InspectionFlights<Int>(); val gate = CompletableDeferred<Unit>(); val calls = AtomicInteger()
        try {
            val a = async { p.await("same", MetadataRequest()) { calls.incrementAndGet(); gate.await(); 42 } }
            val b = async { p.await("same", MetadataRequest()) { calls.incrementAndGet(); 99 } }
            withTimeout(3000) { while (p.subscribers("same") != 2 || calls.get() != 1) delay(10) }
            gate.complete(Unit); assertEquals(42, a.await()); assertEquals(42, b.await()); assertEquals(1, calls.get())
        } finally { p.close() }
    }
    @Test fun cancelling_one_consumer_does_not_kill_another() = runBlocking {
        val p = InspectionFlights<Int>(); val gate = CompletableDeferred<Unit>(); val request = MetadataRequest()
        try {
            val a = async { runCatching { p.await("same", request) { gate.await(); 42 } } }
            val b = async { p.await("same", MetadataRequest()) { gate.await(); 42 } }
            withTimeout(3000) { while (p.subscribers("same") != 2) delay(10) }
            request.cancel(); assertTrue(a.await().exceptionOrNull() is CancellationException)
            gate.complete(Unit); assertEquals(42, b.await())
        } finally { p.close() }
    }
    @Test fun last_subscriber_cancellation_stops_owned_work() = runBlocking {
        val p = InspectionFlights<Int>(); val stopped = CompletableDeferred<Unit>(); val begun = CompletableDeferred<Unit>()
        try {
            val a = launch { p.await("same", MetadataRequest()) { begun.complete(Unit); try { awaitCancellation() } finally { stopped.complete(Unit) } } }
            begun.await(); a.cancelAndJoin(); withTimeout(3000) { stopped.await() }; assertEquals(0, p.subscribers("same"))
        } finally { p.close() }
    }
    @Test fun completed_work_is_not_a_persistent_result_cache() = runBlocking {
        val p = InspectionFlights<Int>(); val calls = AtomicInteger()
        try {
            assertEquals(1, p.await("same", MetadataRequest()) { calls.incrementAndGet() })
            assertEquals(2, p.await("same", MetadataRequest()) { calls.incrementAndGet() })
        } finally { p.close() }
    }
}
