package com.mediahub.grabber

import android.content.Context
import com.mediahub.grabber.engine.UpdatePolicy
import java.io.File

/** Included only in debug builds; never downloads, publishes media, or mutates the live queue. */
object DeveloperDiagnostics {
    fun run(ctx: Context): String {
        val results = mutableListOf<String>()
        var passed = 0
        var failed = 0
        fun record(name: String, test: () -> Unit) {
            try {
                test()
                passed++
                results += "PASS · $name"
            } catch (e: Exception) {
                failed++
                results += "FAIL · $name: ${DiagnosticRedaction.redact(e.message ?: e.javaClass.simpleName).take(250)}"
            } catch (e: LinkageError) {
                failed++
                results += "FAIL · $name: ${e.javaClass.simpleName}"
            }
        }
        record("Python / yt-dlp initialization") {
            Ytdlp.initCore(ctx)
            check(Ytdlp.isReady()) { "Engine did not become ready" }
            check(Ytdlp.version.isNotBlank()) { "yt-dlp version not available" }
        }
        record("FFmpeg executable installed") {
            Ytdlp.initMedia(ctx)
            check(Ytdlp.ffmpegReady && File(Ytdlp.ffmpegPath).canExecute()) { "FFmpeg unavailable" }
        }
        record("aria2 executable installed") {
            Ytdlp.initMedia(ctx)
            check(Ytdlp.ariaReady && File(Ytdlp.aria2Path).canExecute()) { "aria2 unavailable" }
        }
        record("Rust JNI core version") {
            check(Native.isNative()) { "Using Kotlin fallback; JNI core unavailable" }
            check(Native.coreVersion().isNotBlank()) { "JNI returned no version" }
        }
        record("MP3 intent and planner") {
            val row = Ytdlp.quickInfo("https://example.invalid/media").audios.last()
            check(row.audioFormat == "mp3") { "MP3 preset lost conversion intent" }
            val plan = Native.buildPlan(Kind.AUDIO, "", 0, false, false, row.audioFormat, true, false)
            check(plan.args.contains("-x" to "") && plan.args.contains("--audio-format" to "mp3")) {
                "MP3 conversion arguments missing"
            }
        }
        record("Playlist pagination planner") {
            check(Native.buildListPlan(101, 100).args.contains("--playlist-items" to "101-200")) {
                "Playlist page bounds incorrect"
            }
        }
        record("Queue codec and interrupted-job recovery") {
            val sample = Job(url = "https://example.invalid/media", title = "Self-check", uploader = "",
                thumbnail = null, kind = Kind.AUDIO, qualityLabel = "MP3", selector = "ba/b",
                audioFormat = "mp3", status = JobStatus.RUNNING, playlistIndex = 3, clipRange = "0:01-0:02")
            val restored = JobPersistence.decode(JobPersistence.encode(listOf(sample))).single()
            check(restored == sample.copy(status = JobStatus.QUEUED)) { "Queue round-trip failed" }
        }
        record("Private cache read/write") {
            val file = File.createTempFile("self-check-", ".tmp", ctx.cacheDir)
            try {
                file.writeText("MediaGrabber local self-check")
                check(file.readText() == "MediaGrabber local self-check") { "Cache round-trip failed" }
            } finally {
                check(file.delete() || !file.exists()) { "Temporary check file cleanup failed" }
            }
        }
        record("Diagnostic secret redaction") {
            val output = DiagnosticRedaction.redact("https://example.invalid/private?token=check-secret\nAuthorization: Bearer check-secret")
            check(!output.contains("check-secret") && !output.contains("example.invalid")) { "Diagnostic redaction failed" }
        }
        record("Update identity policy") {
            val key = listOf(byteArrayOf(1, 2, 3))
            check(UpdatePolicy.accepts("app", 1, key, "app", 2, key))
            check(!UpdatePolicy.accepts("app", 1, key, "other", 2, key))
            check(!UpdatePolicy.accepts("app", 1, key, "app", 1, key))
            check(!UpdatePolicy.accepts("app", 1, key, "app", 2, listOf(byteArrayOf(9))))
        }
        return buildString {
            appendLine("MediaGrabber ${BuildInfo.version} · DEBUG self-checks")
            appendLine("$passed passed · $failed failed")
            appendLine()
            results.forEach { appendLine(it) }
            appendLine()
            appendLine("NOT RUN: full JVM/Rust CI suites, network extraction/downloads, actual codec conversion, MediaStore/SAF publication, updater install, notifications and process-death UI flows.")
            appendLine("PASS means only the named local check passed, not that the app is bug-free.")
            appendLine()
            append(Diag.dump(ctx))
        }
    }
}
