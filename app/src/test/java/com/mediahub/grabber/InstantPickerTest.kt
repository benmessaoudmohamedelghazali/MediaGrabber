package com.mediahub.grabber

import com.mediahub.grabber.Failures
import com.mediahub.grabber.Kind
import com.mediahub.grabber.Ytdlp
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeoutException

/** v1.4.2: the quality screen must not depend on the network at all. */
class InstantPickerTest {

    // ---- instant thumbnail from any YouTube URL shape ----

    @Test
    fun shorts_url_yields_instant_thumbnail() {
        val thumb = Ytdlp.instantThumbnail("https://www.youtube.com/shorts/PU2p0uCjS10")
        assertEquals("https://i.ytimg.com/vi/PU2p0uCjS10/hqdefault.jpg", thumb)
    }

    @Test
    fun all_youtube_url_shapes_parse() {
        val id = "PU2p0uCjS10"
        listOf(
            "https://www.youtube.com/watch?v=$id&t=3s",
            "https://youtu.be/$id",
            "https://m.youtube.com/shorts/$id?feature=share",
            "https://www.youtube.com/live/$id",
            "https://www.youtube.com/embed/$id"
        ).forEach { assertEquals(it, id, Ytdlp.youtubeId(it)) }
    }

    @Test
    fun non_youtube_link_has_no_instant_thumbnail() {
        assertNull(Ytdlp.instantThumbnail("https://vimeo.com/123456789"))
    }

    // ---- the preset list is usable with zero extraction ----

    @Test
    fun quick_info_is_downloadable_without_any_read() {
        val info = Ytdlp.quickInfo("https://www.youtube.com/shorts/PU2p0uCjS10")
        assertTrue("must offer video rows immediately", info.hasFormats)
        assertTrue(info.videos.isNotEmpty())
        assertTrue(info.audios.isNotEmpty())
        assertTrue("thumbnail comes from the id, no network", info.thumbnail!!.contains("PU2p0uCjS10"))
    }

    @Test
    fun preset_rows_are_selector_expressions() {
        val info = Ytdlp.quickInfo("https://youtu.be/PU2p0uCjS10")
        // A preset is passed to yt-dlp verbatim; an id-based plan would prefix it.
        assertTrue(info.videos.all { it.isPreset })
        assertTrue(info.audios.all { it.isPreset })
        assertEquals(ExtractionPolicy.BEST_H264_SELECTOR, info.videos.first().formatId)
    }

    @Test
    fun real_format_ids_are_not_presets() {
        val row = FormatRow(Kind.VIDEO, "137", "1080p", "", 0, 1080, 30, false, 90)
        assertTrue(!row.isPreset)
    }

    // ---- no exception name ever reaches the user ----

    @Test
    fun timeout_is_explained_in_plain_words() {
        val e = TimeoutException("Stopped after 8 s")
        assertEquals("Took too long", Failures.headline(e))
        assertTrue(Failures.explain(e).contains("Wi-Fi"))
        assertTrue("no class names in the body", !Failures.explain(e).contains("Exception"))
    }

    @Test
    fun the_two_device_screenshots_now_read_as_english() {
        val cancel = Exception("CanceledException: ")
        val json = JSONException("End of input at character 0 of")
        assertTrue(!Failures.headline(cancel).contains("Exception"))
        assertTrue(!Failures.explain(cancel).contains("Exception"))
        assertEquals("Could not read this link", Failures.headline(json))
        assertTrue(!Failures.explain(json).contains("JSON"))
    }

    @Test
    fun network_failure_suggests_presets_instead_of_blocking() {
        val e = Exception("Unable to connect to server: timed out")
        assertEquals("No usable connection", Failures.headline(e))
        assertTrue(Failures.explain(e).contains("presets"))
    }

    @Test
    fun raw_detail_is_still_available_for_bug_reports() {
        val e = IllegalStateException("boom")
        assertTrue(Failures.rawFor(e).startsWith("IllegalStateException"))
    }
}
