package com.mediahub.grabber

import com.mediahub.grabber.Kind
import com.mediahub.grabber.Ytdlp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.5.0: richer presets, link shapes accepted by "Open with", and preset safety. */
class FeatureTest {

    @Test
    fun youtube_link_exposes_full_height_ladder_without_a_read() {
        val info = Ytdlp.quickInfo("https://youtube.com/shorts/PU2p0uCjS10?si=OCX-Mq8u4IPv6FaG")
        val heights = info.videos.map { it.height }.filter { it > 0 }
        assertEquals(listOf(1080, 720, 480, 360), heights)
        assertTrue("best is always first", info.videos.first().height == 0)
    }

    @Test
    fun generic_site_still_offers_a_single_file_fallback() {
        val info = Ytdlp.quickInfo("https://vimeo.com/123456789")
        assertTrue(info.videos.any { it.formatId == "b" })
        assertTrue(info.videos.all { it.isPreset })
    }

    @Test
    fun audio_presets_keep_original_and_mp3() {
        val info = Ytdlp.quickInfo("https://youtu.be/PU2p0uCjS10")
        assertEquals(listOf("Best audio", "MP3"), info.audios.map { it.label })
        assertEquals(Kind.AUDIO, info.audios.first().kind)
    }

    @Test
    fun shared_url_si_parameter_does_not_break_id_parsing() {
        assertEquals(
            "PU2p0uCjS10",
            Ytdlp.youtubeId("https://youtube.com/shorts/PU2p0uCjS10?si=OCX-Mq8u4IPv6FaG")
        )
        // ... and the instant thumbnail ignores the tracking junk
        assertEquals(
            "https://i.ytimg.com/vi/PU2p0uCjS10/hqdefault.jpg",
            Ytdlp.instantThumbnail("https://youtube.com/shorts/PU2p0uCjS10?si=OCX-Mq8u4IPv6FaG")
        )
    }

    @Test
    fun read_budget_is_long_enough_for_a_phone_but_not_endless() {
        val budget = Ytdlp.infoTimeoutMs
        assertTrue("too short for 3 round trips on mobile: $budget", budget >= 15_000)
        assertTrue("user should never face a 30 s wait: $budget", budget <= 25_000)
    }
}
