package com.mediahub.grabber

import com.mediahub.grabber.engine.NativeHttp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeoutException

class PipelineSafetyTest {
    @Test fun literal_addresses_are_redacted_without_losing_timings() {
        val clean = DiagnosticRedaction.redact("peer 192.168.1.2 [2001:db8::123] ::1 elapsed=120ms at 12:30:01")
        assertFalse(clean.contains("192.168.1.2")); assertFalse(clean.contains("2001:db8")); assertFalse(clean.contains("::1"))
        assertTrue(clean.contains("elapsed=120ms")); assertTrue(clean.contains("12:30:01"))
    }
    @Test fun cookies_and_signed_urls_still_cannot_enter_logs() {
        val clean = DiagnosticRedaction.redact("Cookie: SID=secret\nurl=https://cdn.example/v?token=secret&exp=1000")
        assertFalse(clean.contains("secret")); assertFalse(clean.contains("cdn.example"))
    }
    @Test fun private_android_paths_are_removed_from_reportable_diagnostics() {
        val clean = DiagnosticRedaction.redact(
            "cache=/data/user/0/com.example.app/files/private.bin output=/storage/emulated/0/DCIM/family.jpg"
        )
        assertFalse(clean.contains("com.example.app"))
        assertFalse(clean.contains("family.jpg"))
        assertEquals(2, clean.split("[path redacted]").size - 1)
    }
    @Test fun expired_native_budget_stops_before_opening_a_connection() = runBlocking {
        try {
            NativeHttp.budget(1) { Thread.sleep(20); NativeHttp.request("https://example.invalid/no-request") }
            fail("Expected timeout")
        } catch (_: TimeoutException) { }
    }
    @Test fun cancelled_native_lookup_does_not_open_a_connection() = runBlocking {
        try {
            NativeHttp.budget(5000, { true }) { NativeHttp.request("https://example.invalid/no-request") }
            fail("Expected cancellation")
        } catch (_: kotlinx.coroutines.CancellationException) { }
    }
}
