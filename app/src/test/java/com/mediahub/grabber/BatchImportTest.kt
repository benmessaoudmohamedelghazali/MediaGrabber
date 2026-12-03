package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream

class BatchImportTest {
    private fun payload(count: Int = 2): String = JSONObject().apply {
        put("format", "CSV")
        put("duplicate_count", 1)
        put("skipped_items", JSONArray().put(JSONObject().put("reason", "Invalid URL")))
        put("entries", JSONArray().apply {
            repeat(count) { index -> put(JSONObject().put("url", "https://example.org/$index.mp4")
                .put("title", if (index == 0) "First" else "").put("group", "Folder")) }
        })
    }.toString()

    @Test fun reads_utf8_and_removes_bom() {
        val input = "\uFEFFurl,title\nhttps://example.org,أغنية"
        assertEquals(input.removePrefix("\uFEFF"), BatchImport.readText(ByteArrayInputStream(input.toByteArray())))
    }

    @Test fun reads_utf16_bom_from_local_document() {
        val text = "#EXTM3U\n#EXTINF:1,Été\nhttps://example.org/song.mp3"
        val bytes = byteArrayOf(0xff.toByte(), 0xfe.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        assertEquals(text, BatchImport.readText(ByteArrayInputStream(bytes)))
    }

    @Test fun bounded_reader_rejects_oversized_documents() {
        val result = runCatching { BatchImport.readText(ByteArrayInputStream(ByteArray(BatchImport.MAX_BYTES + 1))) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun malformed_text_fails_instead_of_silently_corrupting_urls() {
        val result = runCatching { BatchImport.readText(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28))) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun preview_keeps_order_and_counts_without_exposing_signed_url_in_missing_title() {
        val p = BatchImport.preview(payload())
        assertEquals(2, p.entries.size)
        assertEquals("First", p.entries[0].title)
        assertEquals(2, p.entries[1].sourceIndex)
        assertFalse(p.entries[1].title.contains("https://"))
        assertEquals(1, p.duplicates)
        assertEquals(1, p.skipped)
    }

    @Test fun preview_is_bounded_before_constructing_ui_rows() {
        assertTrue(runCatching { BatchImport.preview(payload(BatchImport.MAX_ITEMS + 1)) }.isFailure)
    }

    @Test fun preview_rejects_credential_and_non_web_urls() {
        for (url in listOf("file:///storage/a.mp4", "https://user:password@example.org/video", "javascript:alert(1)")) {
            val root = JSONObject(payload(1))
            root.getJSONArray("entries").getJSONObject(0).put("url", url)
            assertTrue(runCatching { BatchImport.preview(root.toString()) }.isFailure)
        }
    }

    @Test fun checked_entries_keep_original_order_and_indices() {
        val p = BatchImport.preview(payload(3))
        assertEquals(listOf(1, 3), BatchImport.selected(p, booleanArrayOf(true, false, true)).map { it.sourceIndex })
        assertTrue(BatchImport.selected(p, BooleanArray(3)).isEmpty())
        assertTrue(runCatching { BatchImport.selected(p, BooleanArray(1)) }.isFailure)
    }

    @Test fun audio_modes_set_kind_and_mp3_conversion_intent() {
        assertEquals(Kind.AUDIO, BatchImport.row(BatchImport.Mode.MP3).kind)
        assertEquals("mp3", BatchImport.row(BatchImport.Mode.MP3).audioFormat)
        assertNull(BatchImport.row(BatchImport.Mode.ORIGINAL_AUDIO).audioFormat)
    }

    @Test fun video_modes_have_explicit_quality_caps() {
        val capped = BatchImport.row(BatchImport.Mode.VIDEO_720)
        assertEquals(720, capped.height)
        assertTrue(capped.formatId.contains("height<=720"))
        assertFalse(capped.formatId.endsWith("/b"))
        assertNull(capped.audioFormat)
        assertEquals(1080, BatchImport.row(BatchImport.Mode.VIDEO_1080).height)
    }

    @Test fun building_imported_jobs_does_not_enqueue_or_start_downloads() {
        val before = JobQueue.jobs.value
        val row = BatchImport.row(BatchImport.Mode.MP3)
        val job = Enqueuer.buildJob("https://example.org/song", "Song", "Artist", Kind.AUDIO,
            row, row.label, preset = true, parallel = 4, playlistIndex = 7)
        assertEquals(before, JobQueue.jobs.value)
        assertEquals("mp3", job.audioFormat)
        assertEquals("ba/b", job.selector)
        assertEquals(7, job.playlistIndex)
        assertEquals(4, job.parallelHint)
    }

    @Test fun batch_append_preserves_existing_jobs() {
        val before = JobQueue.jobs.value
        try {
            val row = BatchImport.row(BatchImport.Mode.BEST_VIDEO)
            val jobs = (1..3).map { Enqueuer.buildJob("https://example.org/$it", "Media $it", "", row.kind,
                row, row.label, preset = true, playlistIndex = it) }
            JobQueue.addAll(jobs)
            assertEquals(before + jobs, JobQueue.jobs.value)
            JobQueue.addAll(emptyList())
            assertEquals(before + jobs, JobQueue.jobs.value)
        } finally { JobQueue.set(before) }
    }
}
