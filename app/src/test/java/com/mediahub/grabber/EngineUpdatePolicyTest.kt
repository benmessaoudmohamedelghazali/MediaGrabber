package com.mediahub.grabber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineUpdatePolicyTest {
    @Test
    fun automatic_checks_wait_for_a_day_after_success_and_until_retry_time_after_failure() {
        val successAt = 1_000_000L
        assertFalse(EngineUpdatePolicy.shouldAttempt(
            successAt + EngineUpdatePolicy.CHECK_INTERVAL_MS - 1, successAt, 0
        ))
        assertTrue(EngineUpdatePolicy.shouldAttempt(
            successAt + EngineUpdatePolicy.CHECK_INTERVAL_MS, successAt, 0
        ))
        assertFalse(EngineUpdatePolicy.shouldAttempt(59_999L, 0, 60_000L))
        assertTrue(EngineUpdatePolicy.shouldAttempt(60_000L, 0, 60_000L))
    }

    @Test
    fun retry_delay_doubles_until_capped() {
        assertEquals(EngineUpdatePolicy.INITIAL_RETRY_MS, EngineUpdatePolicy.retryDelay(1))
        assertEquals(2 * EngineUpdatePolicy.INITIAL_RETRY_MS, EngineUpdatePolicy.retryDelay(2))
        assertEquals(EngineUpdatePolicy.MAX_RETRY_MS, EngineUpdatePolicy.retryDelay(31))
        assertEquals(EngineUpdatePolicy.INITIAL_RETRY_MS, EngineUpdatePolicy.retryDelay(0))
    }
}
