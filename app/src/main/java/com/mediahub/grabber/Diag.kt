package com.mediahub.grabber

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tiny on-device log. When a fetch is slow we need the real numbers from the
 * phone (engine unpack, python import, per-attempt wall time, retry used)
 * instead of guessing from a screenshot.
 */
object Diag {

    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var started = System.currentTimeMillis()

    @Synchronized
    fun add(tag: String, msg: String) {
        val t = System.currentTimeMillis() - started
        lines.addLast("${fmt.format(Date())}  +${t}ms  ${DiagnosticRedaction.redact(tag)}: ${DiagnosticRedaction.redact(msg)}")
        while (lines.size > 300) lines.removeFirst()
    }

    inline fun <T> timed(tag: String, block: () -> T): T {
        val t0 = System.nanoTime()
        return try {
            block().also { add(tag, "ok in ${(System.nanoTime() - t0) / 1_000_000}ms") }
        } catch (e: Throwable) {
            add(tag, "FAILED after ${(System.nanoTime() - t0) / 1_000_000}ms: ${(e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName).take(160)}")
            throw e
        }
    }

    @Synchronized
    fun dump(ctx: Context): String = buildString {
        appendLine("Media Grabber ${BuildInfo.version} · vc${BuildInfo.code}")
        appendLine("yt-dlp ${Ytdlp.version.ifEmpty { "?" }} · ${if (Native.isNative()) Native.version() else "kotlin core"}")
        appendLine("android ${android.os.Build.VERSION.RELEASE} (api ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MODEL}")
        appendLine("engine: ${Ytdlp.warmStats}")
        appendLine("ffmpeg=${Ytdlp.ffmpegReady} aria2=${Ytdlp.ariaReady}")
        appendLine("------ log ------")
        lines.forEach { appendLine(it) }
    }
}

/** Version constants backed directly by Gradle BuildConfig. */
object BuildInfo {
    val version: String get() = BuildConfig.VERSION_NAME
    val code: Int get() = BuildConfig.VERSION_CODE
    val commit: String get() = BuildConfig.BUILD_COMMIT
    val isDebug: Boolean get() = BuildConfig.DEBUG

    /** Human-readable build identity, e.g. "6.0.0-alpha.4-debug (89) · 1a2b3c4d5e6f". */
    fun display(): String = "$version ($code) · $commit"
}
