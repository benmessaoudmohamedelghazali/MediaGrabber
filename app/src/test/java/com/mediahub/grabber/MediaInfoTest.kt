package com.mediahub.grabber

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the "empty quality list" bug.
 * Fixtures are real yt-dlp -J output (see src/test/resources).
 */
class MediaInfoTest {

    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().readText()

    @Test
    fun `real video json yields both video and audio rows`() {
        val info = MediaInfo.parse(fixture("ytdlp_video.json"))

        assertTrue("title should be parsed", info.title.isNotBlank())
        assertTrue("uploader should be parsed", info.uploader.isNotBlank())
        assertTrue("expected video qualities", info.videos.isNotEmpty())
        assertTrue("expected audio qualities", info.audios.isNotEmpty())
        assertTrue("hasFormats must be true", info.hasFormats)
        assertFalse("a plain video is not a collection", info.isCollection)

        // highest quality first, deduped per height/fps
        assertEquals(info.videos.first().height, info.videos.maxOf { it.height })
        assertEquals(info.videos.size, info.videos.distinctBy { it.height to it.fps }.size)

        // every row must carry a usable format id
        info.videos.forEach { assertTrue("format id missing", it.formatId.isNotBlank()) }
        info.audios.forEach { assertTrue("format id missing", it.formatId.isNotBlank()) }
    }

    @Test
    fun `playlist json still exposes formats from its first item`() {
        val info = MediaInfo.parse(fixture("ytdlp_playlist.json"))

        assertTrue("collection flag", info.isCollection)
        assertEquals("Big Buck Bunny", info.title)
        assertEquals(7, info.collectionCount)
        assertTrue("formats of the first entry must survive", info.videos.isNotEmpty())
        assertTrue("audio rows from the first entry", info.audios.isNotEmpty())
        assertTrue(info.videos.any { it.height == 1080 })
        assertTrue(info.videos.any { it.height == 720 && it.progressive })
    }

    @Test
    fun `storyboard and codec-less formats are ignored`() {
        val info = MediaInfo.parse(fixture("ytdlp_playlist.json"))
        assertFalse(info.videos.any { it.formatId == "sb0" })
    }

    @Test
    fun `json without formats degrades gracefully instead of throwing`() {
        val info = MediaInfo.parse("""{"_type":"url","title":"x","formats":[]}""")
        assertFalse(info.hasFormats)
        assertEquals("x", info.title)
    }

    @Test
    fun `unknown fields do not break parsing`() {
        val json = JSONObject(fixture("ytdlp_video.json")).put("brand_new_field", 42).toString()
        assertTrue(MediaInfo.parse(json).hasFormats)
    }

    @Test
    fun `format size is estimated from bitrate and duration when byte counts are absent`() {
        val json = """{"title":"Instagram clip","duration":60,"formats":[
            {"format_id":"ig-720","url":"https://cdn.example/video.mp4","height":720,
             "vcodec":"h264","acodec":"aac","ext":"mp4","tbr":1000}
        ]}"""
        val row = MediaInfo.parse(json).videos.single()
        assertEquals(7_500_000L, row.size)
        assertTrue(row.estimated)
    }

    @Test
    fun `reported exact file size takes precedence over bitrate estimate`() {
        val json = """{"title":"Clip","duration":60,"formats":[
            {"format_id":"exact","url":"https://cdn.example/video.mp4","height":720,
             "vcodec":"h264","acodec":"aac","ext":"mp4","tbr":1000,"filesize":1234567}
        ]}"""
        val row = MediaInfo.parse(json).videos.single()
        assertEquals(1_234_567L, row.size)
        assertFalse(row.estimated)
    }

    @Test
    fun `res labels are human friendly`() {
        assertEquals("1080p  HD", Ytdlp.resLabel(1080))
        assertEquals("2160p  4K", Ytdlp.resLabel(2160))
        assertEquals("480p", Ytdlp.resLabel(480))
        assertEquals("original", Ytdlp.resLabel(0))
    }
}
