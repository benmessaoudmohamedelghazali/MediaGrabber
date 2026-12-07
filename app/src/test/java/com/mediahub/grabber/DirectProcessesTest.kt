package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DirectProcessesTest {
    @Test fun silent_process_stops_without_waiting_for_output() {
        val p = DirectProcesses(); p.begin("j")
        val executor = Executors.newSingleThreadExecutor()
        try {
            val started = System.nanoTime()
            val result = executor.submit<Int> { p.run("j", listOf("/bin/sh", "-c", "exec sleep 30"), { true }) }
            Thread.sleep(150); p.stop("j")
            assertEquals(-1, result.get(3, TimeUnit.SECONDS).toInt())
            assertTrue((System.nanoTime() - started) / 1_000_000 < 3000)
        } finally { p.close(); executor.shutdownNow() }
    }
    @Test fun stopped_before_registration_never_runs_command() {
        val p = DirectProcesses(); p.begin("j"); p.stop("j")
        assertEquals(-1, p.run("j", listOf("/does/not/exist"), { true }))
    }
    @Test fun stopped_during_launch_check_is_rechecked_after_registration() {
        val p = DirectProcesses(); p.begin("j")
        val calls = AtomicInteger()
        val r = p.run("j", listOf("/bin/sh", "-c", "exec sleep 30"), {
            if (calls.incrementAndGet() == 1) p.stop("j")
            true
        })
        assertEquals(-1, r)
    }
    @Test fun output_lines_are_bounded_and_exit_codes_are_preserved() {
        val p = DirectProcesses(); p.begin("j")
        val size = AtomicInteger()
        val r = p.run("j", listOf("python3", "-c", "print('x'*200000);exit(7)"), { true }) { size.set(maxOf(size.get(), it.length)) }
        assertEquals(7, r); assertTrue(size.get() in 1..4096)
    }
    @Test fun scope_shutdown_stops_conversion_and_prevents_later_launch() {
        val p = DirectProcesses(); p.begin("j")
        val executor = Executors.newSingleThreadExecutor()
        try {
            val result = executor.submit<Int> { p.run("j", listOf("/bin/sh", "-c", "exec sleep 30"), { true }) }
            Thread.sleep(150); p.close()
            assertEquals(-1, result.get(3, TimeUnit.SECONDS).toInt())
            assertEquals(-1, p.run("x", listOf("/does/not/exist"), { true }))
        } finally { p.close(); executor.shutdownNow() }
    }
    @Test fun finished_attempt_can_start_a_new_resume_session() {
        val p = DirectProcesses(); p.begin("j"); p.stop("j"); p.finish("j"); p.begin("j")
        assertFalse(p.isStopped("j"))
        assertEquals(0, p.run("j", listOf("/bin/sh", "-c", "exit 0"), { true }))
    }
}
