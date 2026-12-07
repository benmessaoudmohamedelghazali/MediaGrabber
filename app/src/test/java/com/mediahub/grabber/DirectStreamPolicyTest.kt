package com.mediahub.grabber

import com.mediahub.grabber.engine.*
import org.junit.Assert.*
import org.junit.Test

class DirectStreamPolicyTest {
    private val source = "https://www.youtube.com/watch?v=abcdefghijk"
    private fun video(id: String = "18", h: Int = 360, url: String = "https://cdn.example/v") =
        DirectStreamCache.StreamCandidate(id, Kind.VIDEO, h, true, url, null, "mp4")

    @Test fun ttl_and_clock_rollback_expire_entries() {
        var now = 1_000_000L
        val s = DirectStreamStore { now }
        s.put(source, listOf(video())); now += 119_999
        assertNotNull(s.find(source, "18", Kind.VIDEO, 0)); now++
        assertNull(s.find(source, "18", Kind.VIDEO, 0))
        s.put(source, listOf(video())); now--
        assertNull(s.find(source, "18", Kind.VIDEO, 0))
    }
    @Test fun earliest_video_or_audio_expiry_has_margin() {
        var now = 1_000_000L
        val s = DirectStreamStore { now }
        val v = video(url = "https://cdn.example/v?expire=1400").copy(progressive = false,
            audioUrl = "https://cdn.example/a?expires=1050")
        s.put(source, listOf(v)); now += 19_999
        assertNotNull(s.find(source, "18", Kind.VIDEO, 0)); now++
        assertNull(s.find(source, "18", Kind.VIDEO, 0))
    }
    @Test fun malformed_duplicate_and_already_expired_values_are_rejected() {
        for (query in listOf("exp=no", "expire=1001", "expires=-1", "exp=9999999999999999999", "exp=1500&exp=1000")) {
            val s = DirectStreamStore { 1_000_000 }
            s.put(source, listOf(video(url = "https://cdn.example/v?$query")))
            assertNull(query, s.find(source, "18", Kind.VIDEO, 0))
        }
    }
    @Test fun hard_lru_capacity_is_enforced() {
        val s = DirectStreamStore { 1_000_000 }
        for (i in 1..32) s.put("https://example.com/$i", listOf(video()))
        assertNotNull(s.find("https://example.com/1", "18", Kind.VIDEO, 0))
        s.put("https://example.com/33", listOf(video()))
        assertEquals(32, s.size()); assertNotNull(s.find("https://example.com/1", "18", Kind.VIDEO, 0))
        assertNull(s.find("https://example.com/2", "18", Kind.VIDEO, 0))
    }
    @Test fun candidate_cap_is_real() {
        val s = DirectStreamStore { 1_000_000 }
        s.put(source, (1..100).map { video(it.toString()) })
        assertNotNull(s.find(source, "64", Kind.VIDEO, 0)); assertNull(s.find(source, "65", Kind.VIDEO, 0))
    }
    @Test fun exact_kind_and_height_misses_never_choose_another_format() {
        val s = DirectStreamStore { 1_000_000 }; s.put(source, listOf(video("18", 720)))
        assertNull(s.find(source, "22", Kind.VIDEO, 0))
        assertNull(s.find(source, "18", Kind.AUDIO, 0))
        assertNull(s.find(source, "", Kind.VIDEO, 360))
    }
    @Test fun unsafe_urls_cookie_headers_and_injection_are_rejected() {
        val invalid = listOf(video(url = "http://cdn.example/v"), video(url = "file:///private/a"),
            video(url = "https://user:secret@cdn.example/v"), video().copy(ext = "../bad"),
            video().copy(headers = mapOf("Cookie" to "session=secret")),
            video().copy(headers = mapOf("User-Agent" to "safe\r\nCookie: secret")))
        val s = DirectStreamStore { 1_000_000 }
        for (v in invalid) { s.put(source, listOf(v)); assertNull(s.find(source, "18", Kind.VIDEO, 0)) }
    }
    @Test fun video_without_companion_audio_is_not_downloaded_silently() {
        val s = DirectStreamStore { 1_000_000 }; s.put(source, listOf(video().copy(progressive = false)))
        assertNull(s.find(source, "18", Kind.VIDEO, 0))
    }
    @Test fun exact_merged_audio_pair_is_checked() {
        DirectStreamCache.clear()
        DirectStreamCache.put(source, "t", listOf(video("137", 1080).copy(progressive = false,
            audioUrl = "https://cdn.example/a", audioFormatId = "140")))
        assertNotNull(DirectStreamCache.select(source, "137+140", Kind.VIDEO))
        assertNull(DirectStreamCache.select(source, "137+251", Kind.VIDEO))
        assertNotNull(DirectStreamCache.select(source, "137+bestaudio[ext=m4a]/137+bestaudio", Kind.VIDEO))
        assertNull(DirectStreamCache.select(source, "999+bestaudio[ext=m4a]/999+bestaudio", Kind.VIDEO))
        DirectStreamCache.clear()
    }
    @Test fun complex_presets_do_not_silently_lose_codec_or_size_constraints() {
        DirectStreamCache.put(source, "t", listOf(video()))
        for (sel in listOf("bestvideo+bestaudio/best", "best[height<=240]", "18[filesize<1M]", "18/22"))
            assertNull(DirectStreamCache.select(source, sel, Kind.VIDEO))
        assertNotNull(DirectStreamCache.select(source, "18/best", Kind.VIDEO))
        DirectStreamCache.invalidate(source); assertNull(DirectStreamCache.find(source, "18", Kind.VIDEO, 0))
    }
}
