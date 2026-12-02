package com.mediahub.grabber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the screen the user actually taps: at least one selectable quality. */
class SelectionFlowTest {

    private fun fixture(n: String): String =
        javaClass.classLoader!!.getResourceAsStream(n)!!.bufferedReader().readText()

    @Test
    fun `video fixture always offers a selectable quality`() {
        val info = MediaInfo.parse(fixture("ytdlp_video.json"))
        assertTrue("picker would show an empty list", info.videos.isNotEmpty())
        assertNotNull(info.videos.firstOrNull())
    }

    @Test
    fun `single format response is synthesised instead of empty`() {
        // shape used by TikTok/Instagram style extractors
        val json = """{"_type":"video","id":"x","title":"clip","uploader":"u",
            "format_id":"h264_540","ext":"mp4","height":540,"vcodec":"h264","acodec":"aac",
            "url":"https://example.com/v.mp4","filesize":1234567}"""
        val info = MediaInfo.parse(json)
        assertTrue("should synthesise a row", info.hasFormats)
        assertEquals("h264_540", info.videos.first().formatId)
        assertEquals(540, info.videos.first().height)
    }

    @Test
    fun `audio-only single format response is synthesised as audio`() {
        val json = """{"_type":"video","id":"x","title":"song","format_id":"audio-1",
            "ext":"m4a","acodec":"mp4a","vcodec":"none","abr":128,"url":"https://e/a.m4a"}"""
        val info = MediaInfo.parse(json)
        assertTrue(info.hasFormats)
        assertTrue(info.audios.isNotEmpty())
    }

    @Test
    fun `collection fixture exposes formats and the collection flag`() {
        val info = MediaInfo.parse(fixture("ytdlp_playlist.json"))
        assertTrue(info.isCollection)
        assertTrue(info.videos.isNotEmpty())
        assertFalse(info.videos.all { it.formatId.isBlank() })
    }
}
