package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test

class GalleryRulesTest {
    private fun m(id: String, audio: Boolean = false, at: Long = 1, size: Long = 10, fav: Boolean = false) =
        SavedMedia(CatalogRules.id("content://media/$id"), "job-$id", "content://media/$id", id, "$id.mp4",
            if (audio) "audio/mpeg" else "video/mp4", size, at, fav)
    @Test fun filters_never_mix_video_audio_and_favorites() {
        val rows = listOf(m("a", true, fav = true), m("b"))
        assertEquals(listOf(rows[0]), CatalogRules.query(rows, "audio", "", "newest"))
        assertEquals(listOf(rows[1]), CatalogRules.query(rows, "video", "", "newest"))
        assertEquals(listOf(rows[0]), CatalogRules.query(rows, "favorites", "", "newest"))
    }
    @Test fun search_covers_title_and_filename_case_insensitively() {
        val rows = listOf(m("Summer"), m("Other"))
        assertEquals(listOf(rows[0]), CatalogRules.query(rows, "all", "  SUM  ", "name"))
        assertEquals(2, CatalogRules.query(rows, "all", ".MP4", "name").size)
    }
    @Test fun sort_is_deterministic_for_all_preferences() {
        val a = m("a", at = 2, size = 2); val b = m("b", at = 1, size = 3)
        assertEquals(listOf(a,b), CatalogRules.query(listOf(b,a), "all", "", "newest"))
        assertEquals(listOf(b,a), CatalogRules.query(listOf(a,b), "all", "", "oldest"))
        assertEquals(listOf(a,b), CatalogRules.query(listOf(b,a), "all", "", "name"))
        assertEquals(listOf(b,a), CatalogRules.query(listOf(a,b), "all", "", "size"))
    }
    @Test fun catalog_codec_preserves_multiple_outputs_and_favorites() {
        val rows = listOf(m("first").copy(jobId="same"), m("second", true, fav=true).copy(jobId="same"))
        assertEquals(rows, CatalogRules.decode(CatalogRules.encode(rows)))
    }
    @Test fun catalog_is_not_truncated_at_history_limit() {
        val rows = (1..350).map { m("$it") }
        assertEquals(350, CatalogRules.decode(CatalogRules.encode(rows)).size)
    }
    @Test fun migration_duplicates_use_canonical_uri_identity() {
        val row = m("one")
        assertEquals(listOf(row), CatalogRules.decode(CatalogRules.encode(listOf(row, row))))
        assertNotEquals(CatalogRules.id("content://media/1"), CatalogRules.id("content://media/11"))
    }
    @Test fun non_content_paths_cannot_be_loaded_as_deletion_targets() {
        val row = m("one").copy(uri="file:///outside")
        try { CatalogRules.decode(CatalogRules.encode(listOf(row))); fail() } catch (_: IllegalArgumentException) { }
    }
    @Test fun history_removal_never_removes_active_jobs() {
        val active = Job(id="active", url="https://example.com", title="", uploader="", thumbnail=null,
            kind=Kind.VIDEO, qualityLabel="", selector="b", status=JobStatus.RUNNING)
        try {
            JobQueue.set(listOf(active, active.copy(id="done", status=JobStatus.DONE)))
            JobQueue.removeHistory("active"); assertEquals(2, JobQueue.jobs.value.size)
            JobQueue.removeHistory("done"); assertEquals(listOf(active), JobQueue.jobs.value)
        } finally { JobQueue.set(emptyList()) }
    }
}
