package com.mediahub.grabber

import com.mediahub.grabber.domain.intake.LinkIntake
import com.mediahub.grabber.domain.intake.MediaLinkRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The domain intake contract used by share, paste, browser and notification flows. */
class LinkIntakeTest {

    @Test
    fun `accepts absolute HTTP and HTTPS links and normalizes the routing host`() {
        val https = LinkIntake.parse("HTTPS://WWW.YouTube.COM/watch?v=aqz-KE-bpKQ")
        val http = LinkIntake.parse("http://media.example:8080/video.mp4")

        assertEquals("www.youtube.com", https?.host)
        assertTrue(https?.isVideoPage == true)
        assertEquals("media.example", http?.host)
        assertEquals("http://media.example:8080/video.mp4", http?.url)
    }

    @Test
    fun `rejects unsupported schemes credentials malformed authorities and unsafe ports`() {
        listOf(
            "javascript:alert(1)",
            "file:///sdcard/video.mp4",
            "//media.example/video.mp4",
            "https:///video.mp4",
            "https://user:secret@media.example/video.mp4",
            "https://media.example:0/video.mp4",
            "https://media.example:65536/video.mp4",
            "https://media.example:not-a-port/video.mp4",
            "https://media.example/has space.mp4",
            "https://x" + "a".repeat(LinkIntake.MAX_URL_LENGTH)
        ).forEach { assertNull("should reject $it", LinkIntake.parse(it)) }
    }

    @Test
    fun `supports internationalized domain names as ASCII routing hosts`() {
        val link = LinkIntake.parse("https://bücher.example/video.mp4")
        assertEquals("xn--bcher-kva.example", link?.host)
        assertEquals("https://bücher.example/video.mp4", link?.url)
    }

    @Test
    fun `extracts a URL from prose and removes unmatched sentence punctuation`() {
        val link = LinkIntake.extract("Watch this: https://youtu.be/aqz-KE-bpKQ, then tell me.")
        assertEquals("https://youtu.be/aqz-KE-bpKQ", link?.url)
        assertEquals("youtu.be", link?.host)
        assertTrue(link?.isVideoPage == true)
    }

    @Test
    fun `keeps balanced parentheses that belong to a URL path`() {
        val link = LinkIntake.extract("https://media.example/clip_(final).mp4.")
        assertEquals("https://media.example/clip_(final).mp4", link?.url)
    }

    @Test
    fun `single YouTube videos stay videos even when shared with a playlist query`() {
        listOf(
            "https://www.youtube.com/watch?list=PL123&v=aqz-KE-bpKQ",
            "https://youtu.be/aqz-KE-bpKQ?list=PL123",
            "https://m.youtube.com/shorts/aqz-KE-bpKQ?list=PL123"
        ).forEach { raw ->
            val link = LinkIntake.parse(raw)
            assertTrue("video page not recognized: $raw", link?.isVideoPage == true)
            assertFalse("video misrouted as collection: $raw", link?.isCollection == true)
            assertFalse("video misrouted to playlist: $raw", link?.isPlaylist == true)
            assertFalse("legacy helper disagrees: $raw", Playlist.looksLikePlaylist(raw))
        }
    }

    @Test
    fun `ambiguous watch links with a video parameter never expand into a playlist`() {
        val link = LinkIntake.parse("https://www.youtube.com/watch?list=PL123&v=&v=bad")
        assertTrue(link?.isVideoPage == true)
        assertFalse(link?.isCollection == true)
        assertFalse(link?.isPlaylist == true)
    }

    @Test
    fun `playlist and creator collection routes share one classification`() {
        val cases = listOf(
            "https://www.youtube.com/playlist?list=PL123" to MediaLinkRequest.Destination.PLAYLIST,
            "https://www.youtube.com/watch?list=PL123" to MediaLinkRequest.Destination.PLAYLIST,
            "https://www.youtube.com/@creator/videos" to MediaLinkRequest.Destination.PLAYLIST,
            "https://www.youtube.com/channel/UC123" to MediaLinkRequest.Destination.PLAYLIST,
            "https://soundcloud.com/artist/sets/favorites" to MediaLinkRequest.Destination.PICKER
        )
        cases.forEach { (url, destination) ->
            val link = LinkIntake.parse(url)
            assertEquals("wrong route for $url", destination, link?.destination)
            assertTrue("collection hint missing for $url", link?.isCollection == true)
            assertEquals("legacy helper disagrees for $url", destination == MediaLinkRequest.Destination.PLAYLIST,
                Playlist.looksLikePlaylist(url))
        }
    }

    @Test
    fun `does not treat text without a valid link as a link`() {
        assertNull(LinkIntake.extract(null))
        assertNull(LinkIntake.extract("No URL here"))
        assertNull(LinkIntake.extract("javascript://not-a-media-link"))
        assertNull(LinkIntake.parse("see https://media.example/video.mp4"))
    }
}
