package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test

class DownloadRecoveryTest {
    @Test fun screenshot_error_is_recognized_as_dns_failure() {
        assertEquals(19, DownloadRecovery.ariaExitCode("ERROR: aria2c exited with code 19  ERROR: aria2c exited with code 19"))
        assertTrue(DownloadRecovery.shouldUseBuiltin(true, 19))
    }

    @Test fun code_parser_is_case_insensitive_and_does_not_match_prefix_of_another_code() {
        assertEquals(19, DownloadRecovery.ariaExitCode("ERROR: ARIA2C exited with code 19\n"))
        assertEquals(190, DownloadRecovery.ariaExitCode("aria2c exited with code 190"))
        assertFalse(DownloadRecovery.shouldUseBuiltin(true, 190))
    }

    @Test fun never_switch_again_after_builtin_failure_or_unrelated_error() {
        assertFalse(DownloadRecovery.shouldUseBuiltin(false, 19))
        assertFalse(DownloadRecovery.shouldUseBuiltin(true, null))
        assertNull(DownloadRecovery.ariaExitCode("HTTP Error 403: Forbidden"))
        assertNull(DownloadRecovery.ariaExitCode(null))
    }

    @Test fun disk_permission_and_integrity_errors_do_not_trigger_engine_switch() {
        listOf(9, 13, 14, 15, 16, 17, 18, 32).forEach {
            assertFalse("Unexpected engine switch for code $it", DownloadRecovery.shouldUseBuiltin(true, it))
        }
    }

    @Test fun recoverable_network_and_resume_errors_can_switch_engines() {
        listOf(1, 2, 5, 6, 7, 8, 19, 22, 23, 24, 29).forEach {
            assertTrue("Missing recovery for code $it", DownloadRecovery.shouldUseBuiltin(true, it))
        }
    }

    @Test fun builtin_retry_removes_external_flags_but_preserves_output_and_security_intent() {
        val original = listOf("--downloader" to "/data/libaria2c.so", "--downloader-args" to "aria2c:-x 16",
            "--max-downloads" to "4", "-N" to "32", "--concurrent-fragments" to "32",
            "--audio-format" to "mp3", "--limit-rate" to "1024", "--no-playlist" to "")
        val retry = DownloadRecovery.builtinArgs(original, 3)
        assertTrue(retry.contains("--downloader" to "native"))
        assertFalse(retry.any { it.first == "--downloader-args" || it.first == "--max-downloads" })
        assertTrue(retry.containsAll(listOf("--audio-format" to "mp3", "--limit-rate" to "1024", "--no-playlist" to "")))
        assertEquals(listOf("3"), retry.filter { it.first == "-N" }.map { it.second })
        assertEquals(listOf("3"), retry.filter { it.first == "--concurrent-fragments" }.map { it.second })
    }

    @Test fun builtin_args_are_idempotent_and_fragment_count_is_bounded() {
        val first = DownloadRecovery.builtinArgs(emptyList(), 999)
        assertEquals(first, DownloadRecovery.builtinArgs(first, 999))
        assertTrue(first.contains("-N" to "32"))
        assertTrue(DownloadRecovery.builtinArgs(emptyList(), 0).contains("-N" to "1"))
    }

    @Test fun old_aria_arguments_no_longer_force_async_dns() {
        val normalized = Native.normalizeAriaArgs("aria2c:-x 16 --async-dns=true --file-allocation=none")
        assertTrue(normalized.contains("--async-dns=false"))
        assertFalse(normalized.contains("--async-dns=true"))
    }

    @Test fun new_fallback_aria_plan_uses_system_dns() {
        val plan = Native.buildPlan(Kind.VIDEO, "", 0, false, false, null, true, true,
            aria2Path = "/data/libaria2c.so")
        val args = plan.args.first { it.first == "--downloader-args" }.second
        assertTrue(args.contains("--async-dns=false"))
        assertFalse(args.contains("--async-dns=true"))
    }
}
