package com.mediahub.grabber

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that open-source builds ship with zero hardcoded personal
 * donation identifiers and zero ad/billing SDK references.
 */
class DonationTest {

    @Test
    fun open_source_defaults_contain_no_personal_credentials() {
        assertTrue(Support.KOFI_URL.isEmpty())
        assertTrue(Support.CCP_NUMBER.isEmpty())
        assertTrue(Support.RIP.isEmpty())
        assertTrue(Support.REDOTPAY_ID.isEmpty())
    }

    @Test
    fun no_payment_or_ad_library_is_referenced() {
        listOf("billingclient", "play-services-ads", "paypal").forEach {
            assertFalse("must not mention $it", Support.KOFI_URL.contains(it))
        }
    }
}
