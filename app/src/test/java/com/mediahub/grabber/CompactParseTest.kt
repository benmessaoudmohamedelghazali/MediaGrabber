package com.mediahub.grabber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The speed work must not change what the user sees.
 * Fixtures are real output of the Rust-planned `--print` pair.
 */
class CompactParseTest {

    private fun fixture(n: String): String =
        javaClass.classLoader!!.getResourceAsStream(n)!!.bufferedReader().readText()

    @Test
    fun `compact video payload yields the same quality grid`() {
        val info = MediaInfo.parseCompact(fixture("compact_video.txt"))

        assertEquals("Big Buck Bunny 60fps 4K - Official Blender Foundation Short Film", info.title)
        assertEquals("Blender", info.uploader)
        assertEquals(635, info.durationSec)
        assertTrue("thumbnail url must survive the compact print", !info.thumbnail.isNullOrEmpty())

        assertTrue("video rows", info.videos.size >= 5)
        assertTrue("audio rows", info.audios.isNotEmpty())
        // the ladder a user expects to see
        val heights = info.videos.map { it.height }.toSet()
        assertTrue("1080p present", heights.contains(1080))
        assertTrue("720p present", heights.contains(720))
        assertTrue("4K present", heights.contains(2160))
        assertTrue("sorted high→low", info.videos.first().height >= info.videos.last().height)
        assertTrue("no storyboards", info.videos.none { it.formatId.startsWith("sb") })
    }

    @Test
    fun `compact playlist payload keeps collection info and formats`() {
        val info = MediaInfo.parseCompact(fixture("compact_playlist.txt"))

        assertTrue("flagged as collection", info.isCollection)
        assertEquals(182, info.collectionCount)
        assertTrue("formats of the first item", info.videos.isNotEmpty())
        assertTrue(info.audios.isNotEmpty())
    }

    @Test
    fun `compact payload is much smaller than the full dump`() {
        val compact = fixture("compact_video.txt").toByteArray().size
        val full = fixture("ytdlp_video.json").toByteArray().size
        // full fixture is already trimmed from 150 KB; compact must still win
        assertTrue("compact=$compact full=$full", compact < full)
    }

    @Test
    fun `falls back to full json when given a dump`() {
        val info = MediaInfo.parseCompact(fixture("ytdlp_video.json"))
        assertTrue(info.hasFormats)
    }

    @Test
    fun `empty payload fails loudly instead of showing an empty list`() {
        val threw = runCatching { MediaInfo.parseCompact("   ") }.isFailure
        assertTrue("must throw so the UI can show an error", threw)
    }
}
