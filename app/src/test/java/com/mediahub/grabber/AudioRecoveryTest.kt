package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AudioRecoveryTest {
    @Test fun mp3_output_arguments_are_unconditional_at_request_boundary() {
        assertTrue(AttemptPolicy.outputArgs(Kind.AUDIO,"mp3").containsAll(listOf("-x" to "", "--audio-format" to "mp3")))
        assertTrue(AttemptPolicy.outputArgs(Kind.VIDEO,"mp3").isEmpty())
        assertTrue(AttemptPolicy.outputArgs(Kind.AUDIO,null).isEmpty())
    }
    @Test fun thumbnail_error_is_never_a_reason_to_redownload() {
        val error = "ERROR: Postprocessing: Supported filetypes for thumbnail embedding are: mp3, mkv/mka, ogg/opus/flac, m4a/mp4/m4v/mov"
        assertTrue(AttemptPolicy.postProcessing(error))
        assertFalse(AttemptPolicy.retry(true, null, error, false))
        assertTrue(AttemptPolicy.retry(true, 19, "network", false))
        assertFalse(AttemptPolicy.retry(true, 19, "network", true))
    }
    @Test fun library_cancellation_is_detected_by_type_without_a_message() {
        class CanceledException : Exception()
        assertTrue(AttemptPolicy.stopped(CanceledException()))
        assertTrue(AttemptPolicy.stopped(RuntimeException(CanceledException())))
        assertFalse(AttemptPolicy.stopped(RuntimeException("network failed")))
    }
    @Test fun artwork_plan_is_local_and_preserves_audio_without_reencoding() {
        val args = AttemptPolicy.artworkArgs(File("song.mp3"), File("cover.webp"), File(".post/song.mp3"))!!
        assertTrue(args.contains("0:a:0")); assertTrue(args.contains("attached_pic"))
        assertTrue(args.contains("copy")); assertFalse(args.any { it.startsWith("http") })
        assertNull(AttemptPolicy.artworkArgs(File("song.webm"), File("cover.jpg"), File(".post/song.webm")))
    }
    @Test fun pause_guard_kills_a_silent_engine_even_after_registration_race() {
        val active = AtomicBoolean(true); val registered = AtomicBoolean(false); val kills = AtomicInteger()
        val started = CountDownLatch(1); val done = CountDownLatch(1)
        val worker = Thread {
            try { EngineProcessGuard.run("attempt", { active.get() }, { if (registered.get()) kills.incrementAndGet() }) {
                started.countDown()
                Thread.sleep(160); registered.set(true)
                val end = System.nanoTime()+TimeUnit.SECONDS.toNanos(2)
                while (kills.get()==0 && System.nanoTime()<end) Thread.sleep(10)
            } } finally { done.countDown() }
        }.apply { start() }
        assertTrue(started.await(1,TimeUnit.SECONDS)); active.set(false)
        assertTrue(done.await(3,TimeUnit.SECONDS)); worker.join(); assertTrue(kills.get()>0)
    }
    @Test fun guard_does_not_start_an_already_paused_attempt() {
        var ran = false
        try { EngineProcessGuard.run("x", { false }, {}) { ran=true }; fail() }
        catch (_: java.util.concurrent.CancellationException) { }
        assertFalse(ran)
    }
    @Test fun exact_audio_rows_keep_mp3_available_without_duplicating_it() {
        val source = listOf(FormatRow(Kind.AUDIO,"140","128k","aac",0,0,0,true,128))
        val rows = AudioOptions.rows(source)
        assertEquals("mp3", rows.last().audioFormat)
        assertEquals(rows, AudioOptions.rows(rows))
        assertEquals(1, AudioOptions.rows(emptyList()).size)
    }
    @Test fun covers_and_hidden_postprocessing_files_are_never_published() {
        val root = java.nio.file.Files.createTempDirectory("post-policy").toFile()
        try {
            for (name in listOf("cover.webp", "cover.jpg", ".post/song.mp3", "video.info.json")) {
                val f=File(root,name).apply { parentFile.mkdirs(); writeText("data") }
                assertFalse(name,JobFiles.publishable(root,f))
            }
        } finally { root.deleteRecursively() }
    }
    @Test fun requested_mp3_override_survives_job_build_and_history_roundtrip() {
        val row=Ytdlp.quickInfo("https://youtu.be/PU2p0uCjS10").audios.first()
        val job=Enqueuer.buildJob("https://example.com", "audio", "", Kind.AUDIO,row,"audio","mp3",preset=true)
        assertEquals("mp3",job.audioFormat)
        assertEquals("mp3",JobPersistence.decode(JobPersistence.encode(listOf(job))).single().audioFormat)
    }
}
