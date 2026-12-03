package com.mediahub.grabber

import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtractionSnapshotTest {
    private fun payload(url: String = "https://cdn.example/media?expire=9999999999") = JSONObject().apply {
        put("_type", "video"); put("id", "abcdefghijk"); put("title", "Example")
        put("extractor", "youtube"); put("extractor_key", "Youtube")
        put("webpage_url", "https://www.youtube.com/watch?v=abcdefghijk")
        put("http_headers", JSONObject().put("User-Agent", "Test agent").put("Referer", "https://example.org/"))
        put("formats", JSONArray().put(JSONObject().put("url", url).put("protocol", "https")
            .put("format_id", "18").put("ext", "mp4").put("height", 360).put("vcodec", "avc1").put("acodec", "mp4a")))
    }
    private val page = "https://www.youtube.com/watch?v=abcdefghijk"

    @Test fun fresh_result_reuses_headers_and_reselects_formats_not_stale_selection() {
        val store = ExtractionSnapshotStore { 1_000_000L }
        val root = payload().put("requested_formats", JSONArray().put("old"))
            .put("filepath", "/untrusted/output").put("__postprocessors", JSONArray().put("unsafe"))
        root.getJSONArray("formats").getJSONObject(0).put("filepath", "/untrusted/nested")
        assertTrue(store.put(page, root.toString(), "engine1"))
        val result = JSONObject(store.get("https://youtu.be/abcdefghijk", "engine1")!!)
        assertEquals("Test agent", result.getJSONObject("http_headers").getString("User-Agent"))
        assertEquals("18", result.getJSONArray("formats").getJSONObject(0).getString("format_id"))
        assertFalse(result.has("requested_formats")); assertFalse(result.toString().contains("untrusted"))
        assertFalse(result.has("__postprocessors"))
    }

    @Test fun ttl_engine_change_and_clock_rollback_invalidate() {
        var time = 1_000_000L
        val store = ExtractionSnapshotStore { time }
        assertTrue(store.put(page, payload().toString(), "engine1"))
        time += ExtractionSnapshotStore.TTL_MS
        assertNull(store.get(page, "engine1"))
        assertTrue(store.put(page, payload().toString(), "engine1"))
        assertNull(store.get(page, "engine2"))
        assertTrue(store.put(page, payload().toString(), "engine1"))
        time -= 1
        assertNull(store.get(page, "engine1"))
    }

    @Test fun explicit_expiry_has_thirty_second_safety_margin() {
        var time = 1_000_000L
        val store = ExtractionSnapshotStore { time }
        assertFalse(store.put(page, payload("https://cdn.example/a?expire=1020").toString(), "v"))
        assertTrue(store.put(page, payload("https://cdn.example/a?expire=1050").toString(), "v"))
        time += 19_999
        assertNotNull(store.get(page, "v"))
        time += 1
        assertNull(store.get(page, "v"))
    }

    @Test fun reject_collections_live_drm_and_local_schemes() {
        val store = ExtractionSnapshotStore { 1_000_000L }
        assertFalse(store.put(page, payload().toString(), "v", collection = true))
        for (root in listOf(payload().put("is_live", true), payload().put("_type", "playlist"),
            payload().put("has_drm", true), payload("file:///tmp/a"), payload("https://user:pass@cdn.example/a"))) {
            assertFalse(store.put(page, root.toString(), "v"))
        }
    }

    @Test fun bad_headers_and_unsupported_protocols_fall_back_instead_of_partial_reuse() {
        val store = ExtractionSnapshotStore { 1_000_000L }
        val root = payload()
        root.getJSONObject("http_headers").put("X-Test", "value\r\nInjected: yes")
        assertFalse(store.put(page, root.toString(), "v"))
        val unsupported = payload()
        unsupported.getJSONArray("formats").getJSONObject(0).put("protocol", "rtmp")
        assertFalse(store.put(page, unsupported.toString(), "v"))
    }

    @Test fun fragment_headers_and_paths_are_retained_but_traversal_is_rejected() {
        val store = ExtractionSnapshotStore { 1_000_000L }
        val root = payload()
        val format = root.getJSONArray("formats").getJSONObject(0)
        format.put("protocol", "http_dash_segments").put("fragment_base_url", "https://cdn.example/")
            .put("http_headers", JSONObject().put("Authorization", "Bearer test-only"))
            .put("fragments", JSONArray().put(JSONObject().put("path", "segments/1.m4s").put("duration", 2)))
        assertTrue(store.put(page, root.toString(), "v"))
        assertTrue(store.get(page, "v")!!.contains("segments/1.m4s"))
        format.getJSONArray("fragments").getJSONObject(0).put("path", "../private")
        assertFalse(store.put(page, root.toString(), "v"))
        assertNull(store.get(page, "v"))
    }

    @Test fun memory_entry_and_payload_limits_are_enforced() {
        val store = ExtractionSnapshotStore { 1_000_000L }
        for (i in 1..4) assertTrue(store.put("https://example.org/$i", payload().toString(), "v"))
        assertNull(store.get("https://example.org/1", "v"))
        assertNotNull(store.get("https://example.org/4", "v"))
        assertFalse(store.put(page, " ".repeat(ExtractionSnapshotStore.MAX_BYTES + 1), "v"))
        assertFalse(store.put(page, payload().toString(), ""))
    }

    @Test fun persistent_quality_cache_does_not_receive_signed_stream_urls_or_headers() {
        val compact = ExtractionSnapshots.compactForCache(payload().toString())
        assertFalse(compact.contains("cdn.example")); assertFalse(compact.contains("Referer"))
        assertFalse(compact.contains("User-Agent"))
        assertEquals("Example", MediaInfo.parseCompact(compact).title)
        assertTrue(MediaInfo.parseCompact(compact).hasFormats)
    }

    @Test fun load_info_command_has_no_page_url_and_keeps_requested_quality() {
        val req = YoutubeDLRequest(emptyList<String>()).addOption("--load-info-json", "/private/temp.info.json").addOption("-f", "18")
        val command = req.buildCommand()
        assertTrue(command.contains("--load-info-json")); assertTrue(command.contains("18"))
        assertFalse(command.any { it.startsWith("https://") })
    }

    @Test fun invalidation_and_clear_force_fresh_extraction() {
        val store = ExtractionSnapshotStore { 1_000_000L }
        assertTrue(store.put(page, payload().toString(), "v"))
        store.invalidate(page); assertNull(store.get(page, "v"))
        assertTrue(store.put(page, payload().toString(), "v"))
        store.clear(); assertNull(store.get(page, "v"))
    }

    @Test fun local_thumbnail_and_page_fields_cannot_enter_download_handoff() {
        val store = ExtractionSnapshotStore { 1_000_000L }
        assertFalse(store.put(page, payload().put("thumbnail", "file:///private/image").toString(), "v"))
        assertFalse(store.put(page, payload().put("webpage_url", "file:///private/page").toString(), "v"))
    }

    @Test fun storyboard_does_not_disable_reuse_of_real_audio_video() {
        val root = payload()
        root.getJSONArray("formats").put(JSONObject().put("protocol", "mhtml").put("vcodec", "images").put("acodec", "none"))
        val store = ExtractionSnapshotStore { 1_000_000L }
        assertTrue(store.put(page, root.toString(), "v"))
        assertEquals(1, JSONObject(store.get(page, "v")!!).getJSONArray("formats").length())
    }
}
