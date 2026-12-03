package com.mediahub.grabber

import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList

class AuditRegressionTest {
    private fun row(kind: Kind = Kind.VIDEO, id: String = "137", label: String = "1080p",
                    height: Int = 1080, mp3: String? = null) =
        FormatRow(kind, id, label, "", 0, height, 0, false, 1, mp3)

    private fun job(status: JobStatus = JobStatus.QUEUED) = Job(
        id = "test", url = "https://example.org/video", title = "Title", uploader = "Author",
        thumbnail = null, kind = Kind.AUDIO, qualityLabel = "MP3", selector = "ba/b",
        audioFormat = "mp3", extraArgs = listOf("--audio-format" to "mp3", "-x" to ""),
        mergeOutput = true, playlist = true, status = status, parallelHint = 3,
        playlistIndex = 8, clipRange = "0:10-0:20"
    )

    @Test fun mp3_preset_carries_explicit_intent() {
        val rows = Ytdlp.quickInfo("https://youtu.be/PU2p0uCjS10").audios
        assertNull(rows.first().audioFormat)
        assertEquals("mp3", rows.last().audioFormat)
    }

    @Test fun fallback_audio_plan_converts_mp3_only_when_requested() {
        fun plan(format: String?) = Native.buildPlan(Kind.AUDIO, "", 0, false, false, format, true, false)
        assertTrue(plan("mp3").args.contains("-x" to ""))
        assertTrue(plan("mp3").args.contains("--audio-format" to "mp3"))
        assertFalse(plan(null).args.any { it.first == "-x" })
    }

    @Test fun fallback_video_merge_matches_ffmpeg_availability() {
        assertTrue(Native.buildPlan(Kind.VIDEO, "137", 1080, false, false, null, true, false).merge)
        assertFalse(Native.buildPlan(Kind.VIDEO, "18", 360, true, false, null, false, false).merge)
    }

    @Test fun fallback_playlist_pages_are_bounded() {
        assertTrue(Native.buildListPlan(101, 100).args.contains("--playlist-items" to "101-200"))
        assertTrue(Native.buildListPlan(0, 10).args.contains("--playlist-items" to "1-10"))
        assertFalse(Native.buildListPlan().args.any { it.first == "--playlist-items" })
    }

    @Test fun quality_survives_reordered_and_renamed_exact_formats() {
        val selected = row()
        val replacement = row(label = "1080p HD")
        val (rows, index) = QualitySelection.restore(selected, listOf(row(id = "18", height = 360), replacement))
        assertEquals(replacement, rows[index])
    }

    @Test fun quality_preset_matches_height_not_decorated_label() {
        val preset = row(id = "bv*[height<=1080]+ba/b", label = "1080p")
        val exact = row(label = "1080p HD")
        val (rows, index) = QualitySelection.restore(preset, listOf(row(height = 720), exact))
        assertEquals(exact, rows[index])
    }

    @Test fun missing_quality_keeps_selected_selector_not_row_zero() {
        val selected = row(id = "bv*[height<=720]+ba/b", height = 720)
        val (rows, index) = QualitySelection.restore(selected, listOf(row()))
        assertEquals(selected, rows[index])
    }

    @Test fun mp3_is_not_confused_with_original_same_selector() {
        val mp3 = row(Kind.AUDIO, "ba/b", "MP3", 0, "mp3")
        val original = row(Kind.AUDIO, "ba/b", "Best audio", 0)
        val (rows, index) = QualitySelection.restore(mp3, listOf(original))
        assertEquals("mp3", rows[index].audioFormat)
    }

    @Test fun tab_switch_does_not_keep_other_kind() {
        val audio = row(Kind.AUDIO, "ba/b", "Audio", 0)
        val (rows, index) = QualitySelection.restore(row(), listOf(audio))
        assertEquals(listOf(audio), rows)
        assertEquals(0, index)
    }

    @Test fun queue_roundtrip_preserves_complete_download_plan() {
        val queued = job()
        assertEquals(queued, JobPersistence.decode(JobPersistence.encode(listOf(queued))).single())
    }

    @Test fun queue_restores_interrupted_running_but_preserves_paused() {
        val decoded = JobPersistence.decode(JobPersistence.encode(listOf(job(JobStatus.RUNNING), job(JobStatus.PAUSED))))
        assertEquals(JobStatus.QUEUED, decoded.first().status)
        assertEquals(JobStatus.PAUSED, decoded.last().status)
    }

    @Test fun old_history_remains_readable() {
        val old = """[{"id":"old","url":"https://example.org","status":"DONE","kind":"VIDEO"}]"""
        val decoded = JobPersistence.decode(old).single()
        assertEquals(JobStatus.DONE, decoded.status)
        assertTrue(decoded.extraArgs.isEmpty())
        assertFalse(decoded.playlist)
    }

    @Test fun history_limit_never_drops_active_or_paused_jobs() {
        val active = (0..220).map { job().copy(id = "q$it") }
        val paused = job(JobStatus.PAUSED).copy(id = "paused")
        val finished = (0..250).map { job(JobStatus.DONE).copy(id = "f$it", finishedAt = it.toLong()) }
        val retained = JobPersistence.retained(active + paused + finished, true)
        assertEquals(422, retained.size)
        assertTrue(retained.containsAll(active + paused))
        assertEquals(200, retained.count { it.isFinished })
    }

    @Test fun history_off_removes_only_terminal_jobs() {
        val jobs = JobStatus.values().map { job(it) }
        assertEquals(setOf(JobStatus.QUEUED, JobStatus.RUNNING, JobStatus.PAUSED),
            JobPersistence.retained(jobs, false).map { it.status }.toSet())
    }

    @Test fun zero_speed_has_no_winner() {
        assertNull(SpeedTest.evaluate(0, 0).winner)
        assertEquals(SpeedTest.Engine.NATIVE, SpeedTest.evaluate(0, 1000).winner)
        assertEquals(SpeedTest.Engine.ARIA2, SpeedTest.evaluate(2000, 1000).winner)
    }

    @Test fun sample_accepts_targeted_partial_only_after_real_data() {
        val sample = BenchmarkSample(6 * 1024 * 1024)
        assertFalse(sample.observe(0, 1000))
        assertFalse(sample.observe(1000, 2000))
        assertTrue(sample.observe(6 * 1024 * 1024, 4000))
        assertTrue(sample.bps(false, 4100) > 0)
    }

    @Test fun skipped_or_failed_download_is_not_a_measurement() {
        val skipped = BenchmarkSample(100)
        skipped.observe(0, 10)
        assertEquals(0, skipped.bps(true, 10))
        val failed = BenchmarkSample(100)
        failed.observe(50, 10)
        assertEquals(0, failed.bps(false, 10))
    }

    @Test fun sample_wall_timeout_is_failure_without_data() {
        val sample = BenchmarkSample(100)
        assertTrue(sample.observe(0, 40_000))
        assertEquals(0, sample.bps(false, 40_000))
    }

    @Test fun diagnostic_redaction_drops_private_paths_and_credentials() {
        val redacted = DiagnosticRedaction.redact("url=https://user:pass@host/private?token=abc#fragment token=secret Authorization=Bearer123")
        listOf("user", "pass@", "host", "private", "abc", "fragment", "secret", "Bearer123").forEach {
            assertFalse("Leaked $it: $redacted", redacted.contains(it))
        }
    }

    @Test fun direct_file_metadata_never_promises_loading() {
        val info = Ytdlp.quickInfo("https://example.org/song.mp3")
        assertFalse(info.uploader.contains("loading", true))
        assertTrue(info.uploader.contains("Direct"))
    }

    @Test fun overlapping_metadata_cancellation_is_request_local() = runBlocking {
        val destroyed = CopyOnWriteArrayList<String>()
        val first = MetadataRequest { destroyed.add(it) }
        val second = MetadataRequest { destroyed.add(it) }
        val began = CountDownLatch(2)
        val release = CountDownLatch(1)
        var firstId = ""
        var secondId = ""
        val a = async(Dispatchers.IO) {
            runCatching { first.execute(5000) { id -> firstId = id; began.countDown(); release.await(3, TimeUnit.SECONDS); "a" } }
        }
        val b = async(Dispatchers.IO) {
            second.execute(5000) { id -> secondId = id; began.countDown(); release.await(3, TimeUnit.SECONDS); "b" }
        }
        assertTrue(withContext(Dispatchers.IO) { began.await(3, TimeUnit.SECONDS) })
        first.cancel()
        assertTrue(destroyed.contains(firstId))
        assertFalse(destroyed.contains(secondId))
        release.countDown()
        assertTrue(a.await().isFailure)
        assertEquals("b", b.await())
    }
    @Test fun benchmark_uses_received_bytes_not_sparse_destination_length() {
        assertEquals(6291456L, BenchmarkTelemetry.bytes("[sample]bytes=6291456"))
        assertEquals(1572864L, BenchmarkTelemetry.bytes("[#abc123 1.5MiB/100MiB(1%) CN:16 DL:1MiB]"))
        assertNull(BenchmarkTelemetry.bytes("[download] Destination: huge.mp4"))
    }

    @Test fun fallback_info_requests_compact_payload_not_a_download() {
        val args = Native.buildInfoPlan(false).args
        assertTrue(args.contains("--dump-single-json" to ""))
        assertTrue(args.contains("--skip-download" to ""))
        assertTrue(args.contains("--no-playlist" to ""))
        assertFalse(args.any { it.first == "--print" })
    }

    @Test fun updater_requires_same_package_and_signer_with_newer_version() {
        val key = listOf(byteArrayOf(1, 2, 3))
        fun accepts(pkg: String = "app", version: Long = 31, signers: List<ByteArray> = key) =
            com.mediahub.grabber.engine.UpdatePolicy.accepts("app", 30, key, pkg, version, signers)
        assertTrue(accepts())
        assertFalse(accepts(pkg = "impostor"))
        assertFalse(accepts(version = 30))
        assertFalse(accepts(version = 29))
        assertFalse(accepts(signers = emptyList()))
        assertFalse(accepts(signers = listOf(byteArrayOf(9))))
    }

    @Test fun updater_does_not_confuse_duplicate_and_multiple_signers() {
        val a = byteArrayOf(1); val b = byteArrayOf(2)
        assertFalse(com.mediahub.grabber.engine.UpdatePolicy.accepts(
            "app", 30, listOf(a, b), "app", 31, listOf(a, a)))
    }

    @Test fun cancelled_metadata_request_cannot_start_a_process() = runBlocking {
        val request = MetadataRequest { }
        request.cancel()
        var invoked = false
        val result = runCatching { request.execute(1000) { invoked = true; "unexpected" } }
        assertTrue(result.isFailure)
        assertFalse(invoked)
    }

    @Test fun metadata_timeout_targets_the_active_request() = runBlocking {
        val stopped = CountDownLatch(1)
        val request = MetadataRequest { stopped.countDown() }
        val result = runCatching {
            request.execute(100) {
                assertTrue(stopped.await(3, TimeUnit.SECONDS))
                "late result"
            }
        }
        assertTrue(result.exceptionOrNull() is java.util.concurrent.TimeoutException)
    }

    @Test fun diagnostics_redact_multiword_auth_and_full_cookie_headers() {
        val text = DiagnosticRedaction.redact("Authorization: Bearer private-secret\nCookie: session=secret; csrf=private")
        assertFalse(text.contains("private"))
        assertFalse(text.contains("secret"))
        assertFalse(text.contains("session="))
    }

}
