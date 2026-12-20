package com.mediahub.grabber

import com.mediahub.grabber.domain.intake.LinkIntake
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRequestTest {

    @Test
    fun request_handoff_is_serializable_and_preserves_preview_formats() {
        val link = LinkIntake.parse("https://www.youtube.com/watch?v=abc12345678&list=PL123")
        assertNotNull(link)
        val media = MediaInfo.quick(
            title = "A title",
            uploader = "A creator",
            thumbnail = "https://example.com/thumb.jpg",
            videos = listOf(FormatRow(Kind.VIDEO, "137", "1080p", "mp4", 1_024, 1080, 30, false, 100)),
            audios = listOf(FormatRow(Kind.AUDIO, "140", "128k", "m4a", 256, 0, 0, true, 80))
        )
        val request = MediaRequest(link!!, media, refined = true)

        val bytes = ByteArrayOutputStream().use { output ->
            ObjectOutputStream(output).use { it.writeObject(request) }
            output.toByteArray()
        }
        val restored = ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() as MediaRequest }

        assertEquals(request.url, restored.url)
        assertEquals("A title", restored.media.title)
        assertEquals("A creator", restored.media.uploader)
        assertEquals("137", restored.media.videos.single().formatId)
        assertEquals("140", restored.media.audios.single().formatId)
        assertTrue(restored.refined)
        assertFalse(restored.collectionMode)
        assertFalse(restored.playlistMode)
    }

    @Test
    fun collection_routing_is_explicit_and_video_in_a_playlist_remains_single_video() {
        val collection = MediaRequest(
            LinkIntake.parse("https://www.youtube.com/playlist?list=PL123")!!,
            MediaInfo.quick("Playlist", "YouTube", null, emptyList(), emptyList())
        )
        val video = MediaRequest(
            LinkIntake.parse("https://www.youtube.com/watch?v=abc12345678&list=PL123")!!,
            MediaInfo.quick("Video", "YouTube", null, emptyList(), emptyList())
        )

        assertTrue(collection.collectionMode)
        assertTrue(collection.playlistMode)
        assertFalse(video.collectionMode)
        assertFalse(video.playlistMode)
    }
}
