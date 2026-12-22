package com.mediahub.grabber

import com.mediahub.grabber.ui.PlayerControlsPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaTenPolicyTest {

    // ---------------- 10,000-line ring buffer ----------------

    @Test
    fun lineRing_default_capacity_is_exactly_10000_and_keeps_newest_fifo() {
        assertEquals(10_000, LineRing.MAX_LOG_LINES)
        val ring = LineRing()
        for (i in 1..12_345) ring.add("line-$i")
        assertEquals(10_000, ring.size)
        val snap = ring.snapshot()
        assertEquals(10_000, snap.size)
        assertEquals("line-2346", snap.first())
        assertEquals("line-12345", snap.last())
        // Sequential order inside the ring is strictly FIFO order of surviving lines.
        for (i in 1 until snap.size) {
            val a = snap[i - 1].removePrefix("line-").toInt()
            val b = snap[i].removePrefix("line-").toInt()
            assertEquals(a + 1, b)
        }
    }

    @Test
    fun lineRing_addAll_and_clear_behave_consistently() {
        val ring = LineRing(capacity = 5)
        ring.addAll(listOf("a", "b", "c", "d", "e", "f", "g"))
        assertEquals(listOf("c", "d", "e", "f", "g"), ring.snapshot())
        ring.add("h")
        assertEquals(listOf("d", "e", "f", "g", "h"), ring.snapshot())
        ring.clear()
        assertEquals(0, ring.size)
        assertTrue(ring.snapshot().isEmpty())
    }

    // ---------------- Player policy ----------------

    @Test
    fun player_seek_10s_clamps_to_bounds() {
        assertEquals(10_000L, PlayerControlsPolicy.SEEK_STEP_MS)
        assertEquals(0L, PlayerControlsPolicy.seekBackward(3_000L))
        assertEquals(0L, PlayerControlsPolicy.seekBackward(0L))
        assertEquals(15_000L, PlayerControlsPolicy.seekBackward(25_000L))
        assertEquals(30_000L, PlayerControlsPolicy.seekForward(20_000L, 50_000L))
        assertEquals(50_000L, PlayerControlsPolicy.seekForward(45_000L, 50_000L))
        assertEquals(Long.MAX_VALUE, PlayerControlsPolicy.seekForward(Long.MAX_VALUE - 5L, 0L))
    }

    @Test
    fun player_hold_speed_is_2x_and_speed_options_keep_1x() {
        assertEquals(2.0f, PlayerControlsPolicy.HOLD_SPEED)
        assertTrue(PlayerControlsPolicy.SPEED_OPTIONS.contains(1.0f))
        assertTrue(PlayerControlsPolicy.SPEED_OPTIONS.contains(2.0f))
        assertTrue(PlayerControlsPolicy.SPEED_OPTIONS.first() > 0f)
    }

    @Test
    fun player_vertical_swipe_brightness_and_volume_clamp() {
        assertTrue(PlayerControlsPolicy.isVerticalSwipe(dx = 4f, dy = 80f))
        assertTrue(PlayerControlsPolicy.isVerticalSwipe(dx = -4f, dy = -80f))
        assertFalse(PlayerControlsPolicy.isVerticalSwipe(dx = 120f, dy = 10f))

        // Upward drag (positive upPx) raises brightness/volume; downward lowers it.
        val bUp = PlayerControlsPolicy.brightnessAfterDrag(0.5f, 100f, 200f)
        assertTrue(bUp > 0.5f)
        val bDown = PlayerControlsPolicy.brightnessAfterDrag(0.5f, -100f, 200f)
        assertTrue(bDown < 0.5f)
        assertEquals(1.0f, PlayerControlsPolicy.brightnessAfterDrag(0.95f, 1000f, 100f), 0.0001f)
        assertEquals(0.02f, PlayerControlsPolicy.brightnessAfterDrag(0.03f, -1000f, 100f), 0.0001f)

        assertEquals(10, PlayerControlsPolicy.volumeAfterDrag(5, 10, 50f, 100f))
        assertEquals(10, PlayerControlsPolicy.volumeAfterDrag(9, 10, 500f, 100f))
        assertEquals(0, PlayerControlsPolicy.volumeAfterDrag(1, 10, -500f, 100f))
    }

    @Test
    fun player_formatTime_formats_minutes_and_hours() {
        assertEquals("0:00", PlayerControlsPolicy.formatTime(0L))
        assertEquals("0:00", PlayerControlsPolicy.formatTime(-50L))
        assertEquals("1:05", PlayerControlsPolicy.formatTime(65_000L))
        assertEquals("10:00", PlayerControlsPolicy.formatTime(600_000L))
        assertEquals("1:01:01", PlayerControlsPolicy.formatTime(3_661_000L))
    }

    // ---------------- Gallery batch favorite rules ----------------

    @Test
    fun gallery_batch_favorite_is_smart_and_single_commit_safe() {
        fun m(id: String, fav: Boolean) = SavedMedia(
            id = id, jobId = "job-$id", uri = "content://media/$id",
            title = id, name = "$id.mp4", mime = "video/mp4",
            bytes = 100L, savedAt = 10L, favorite = fav
        )
        val items = listOf(m("1", true), m("2", false), m("3", true))

        // Mixed selection -> Favorite all selected.
        assertTrue(CatalogRules.batchFavoriteTarget(listOf(true, false, true)))
        val favAll = CatalogRules.applyFavorite(items, listOf("1", "2", "3"), true)
        assertTrue(favAll.all { it.favorite })

        // All favorites -> Unfavorite all selected.
        assertFalse(CatalogRules.batchFavoriteTarget(favAll.map { it.favorite }))
        val unfavAll = CatalogRules.applyFavorite(favAll, listOf("1", "2", "3"), false)
        assertTrue(unfavAll.none { it.favorite })

        // Only touches targeted IDs and removes by id list cleanly.
        val partial = CatalogRules.applyFavorite(items, listOf("2"), true)
        assertEquals(listOf(true, true, true), partial.map { it.favorite })
        assertEquals(listOf("3"), CatalogRules.removeByIds(items, listOf("1", "2")).map { it.id })
        assertEquals(items, CatalogRules.removeByIds(items, emptyList()))
    }

    // ---------------- Support details restored defaults & safe URLs ----------------

    @Test
    fun support_defaults_contain_real_verified_methods() {
        val d = SupportDetails.DEFAULT
        assertEquals("https://ko-fi.com/elmohamed", d.kofiUrl)
        assertTrue(d.hasKofi)
        assertEquals("0043936110", d.ccpNumber)
        assertEquals("32", d.ccpKey)
        assertEquals("0043936110 clé 32", d.ccpDisplay)
        assertEquals("0043936110", d.copyableCcp)
        assertTrue(d.hasCcp)

        assertEquals("00799999004393611035", d.ripDigits)
        assertEquals("007 99999 0043936110 35", d.formattedRip)
        assertEquals("00799999004393611035", d.copyableRip)
        assertTrue(d.hasRip)

        assertEquals("mohamedghazali637@gmail.com", d.paypalEmail)
        assertTrue(d.hasPaypal)
        assertTrue(SupportDetails.isOpenableHttpsUrl(d.paypalOpenUrl))
        // Never touches Support.kt getters which intentionally mirror BuildConfig defaults for open-source builds.
        assertTrue(Support.KOFI_URL.isEmpty())
        assertTrue(Support.CCP_NUMBER.isEmpty())
        assertTrue(Support.RIP.isEmpty())
    }

    @Test
    fun support_paypal_open_url_uses_paypalme_when_valid_otherwise_paypal_home() {
        val withLink = SupportDetails.DEFAULT.copy(paypalUrl = "https://paypal.me/elmohamed")
        assertEquals("https://paypal.me/elmohamed", withLink.paypalOpenUrl)
        assertEquals("https://paypal.me/elmohamed", withLink.paypalUrl)

        val noLink = SupportDetails.DEFAULT.copy(paypalUrl = "")
        assertEquals("https://www.paypal.com/", noLink.paypalOpenUrl)
        assertTrue(noLink.hasPaypal) // via verified paypalEmail
    }

    @Test
    fun support_url_normalization_accepts_https_and_rejects_dangerous_schemes() {
        assertEquals("https://paypal.me/someone", SupportDetails.normalizeHttpsInput("paypal.me/someone"))
        assertEquals("https://paypal.me/someone", SupportDetails.normalizeHttpsInput("http://paypal.me/someone"))
        assertEquals("https://paypal.me/someone", SupportDetails.normalizeHttpsInput("https://paypal.me/someone"))
        assertEquals("", SupportDetails.normalizeHttpsInput("javascript:alert(1)"))
        assertEquals("", SupportDetails.normalizeHttpsInput("intent://evil"))
        assertEquals("", SupportDetails.normalizeHttpsInput("file:///sdcard/a"))
        assertEquals("", SupportDetails.normalizeHttpsInput("content://foo"))
        assertEquals("", SupportDetails.normalizeHttpsInput("   "))

        assertTrue(SupportDetails.isOpenableHttpsUrl("https://ko-fi.com/elmohamed"))
        assertFalse(SupportDetails.isOpenableHttpsUrl("http://ko-fi.com/elmohamed"))
        assertFalse(SupportDetails.isOpenableHttpsUrl("javascript:alert(1)"))
        assertFalse(SupportDetails.isOpenableHttpsUrl("intent://scan/#Intent;end"))
        assertFalse(SupportDetails.isOpenableHttpsUrl("https://no-dot-host"))
        assertFalse(SupportDetails.isOpenableHttpsUrl("https://foo bar.com/x"))
        assertFalse(SupportDetails.isOpenableHttpsUrl(""))
    }
}
