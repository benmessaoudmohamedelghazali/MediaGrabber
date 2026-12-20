package com.mediahub.grabber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Playlist detection, listing parse and the bulk selection rules. */
class PlaylistTest {

    private fun line(i: Int, id: String, title: String, dur: Int = 60) =
        """{"id":"$id","url":"https://www.youtube.com/watch?v=$id","title":"$title","duration":$dur,"playlist_index":$i}"""

    private fun items() = Playlist.parse(
        (1..5).joinToString("\n") { line(it, "vid0000000$it", "Video $it", 60 * it) }
    )

    @Test
    fun playlist_urls_are_detected_without_a_network_call() {
        listOf(
            "https://www.youtube.com/playlist?list=PL123",
            "https://www.youtube.com/@channel/videos",
            "https://www.youtube.com/channel/UC123",
            "https://www.youtube.com/user/name",
            "https://www.youtube.com/watch?list=PL123"
        ).forEach { assertTrue("should be a playlist: $it", Playlist.looksLikePlaylist(it)) }
    }

    @Test
    fun a_video_inside_a_playlist_stays_a_video() {
        assertFalse(Playlist.looksLikePlaylist("https://www.youtube.com/watch?v=PU2p0uCjS10&list=PL123"))
        assertFalse(Playlist.looksLikePlaylist("https://youtube.com/shorts/PU2p0uCjS10"))
    }

    @Test
    fun listing_keeps_every_entry_and_drops_broken_lines() {
        val raw = line(1, "aaaaaaaaaaa", "First") + "\nnot json\n" + line(2, "bbbbbbbbbbb", "Second")
        val list = Playlist.parse(raw)
        assertEquals(2, list.size)
        assertEquals("First", list[0].title)
        assertEquals("https://i.ytimg.com/vi/bbbbbbbbbbb/mqdefault.jpg", list[1].thumb)
    }

    @Test
    fun select_all_then_clear_all() {
        val list = items()
        val sel = PlaylistSelection(list)
        assertTrue(sel.noneSelected)
        sel.toggleAll()
        assertTrue(sel.allSelected)
        assertEquals(5, sel.selectedCount)
        assertEquals(60 + 120 + 180 + 240 + 300, sel.selectedDuration())
        sel.toggleAll()
        assertTrue(sel.noneSelected)
    }

    @Test
    fun individual_ticks_keep_playlist_order() {
        val list = items()
        val sel = PlaylistSelection(list)
        sel.toggle(list[3])
        sel.toggle(list[1])
        assertEquals(listOf(2, 4), sel.selected().map { it.index })
        assertFalse(sel.allSelected)
        sel.toggle(list[1])
        assertEquals(listOf(4), sel.selected().map { it.index })
    }

    @Test
    fun restored_selection_ignores_items_missing_from_a_refreshed_playlist() {
        val list = items()
        val sel = PlaylistSelection(list.take(3))
        sel.restoreSelected(listOf(Playlist.key(list[1]), Playlist.key(list[4])))

        assertEquals(listOf(2), sel.selected().map { it.index })
    }

    @Test
    fun parallel_setting_is_bounded_1_to_10() {
        assertTrue(Prefs.LIMITS.first == 1 && Prefs.LIMITS.last == 10)
        assertEquals(1, Prefs.clampParallel(0))
        assertEquals(10, Prefs.clampParallel(99))
        assertEquals(6, Prefs.clampParallel(6))
    }
}
