package com.mediahub.grabber

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File

/**
 * Benchmarks aria2c (multi-connection) vs. yt-dlp's built-in fragmented
 * downloader on a real progressive stream (no ffmpeg/--download-sections),
 * then stores the faster engine for subsequent downloads.
 */
object SpeedTest {

    data class Result(
        val aria2Bps: Long,
        val nativeBps: Long,
        val winner: Engine,
        val note: String
    )

    enum class Engine { ARIA2, NATIVE }

    private const val K_ENGINE = "engine_choice"
    private const val K_BPS = "engine_bps"

    const val TEST_URL = "https://www.youtube.com/watch?v=aqz-KE-bpKQ" // Big Buck Bunny (CC-BY)

    fun chosen(ctx: Context): Engine? = when (ctx.getSharedPreferences("grabber_prefs", 0)
        .getString(K_ENGINE, "")) {
        "aria2" -> Engine.ARIA2
        "native" -> Engine.NATIVE
        else -> null
    }

    fun lastBps(ctx: Context): Long =
        ctx.getSharedPreferences("grabber_prefs", 0).getLong(K_BPS, 0L)

    fun remember(ctx: Context, r: Result) {
        ctx.getSharedPreferences("grabber_prefs", 0).edit()
            .putString(K_ENGINE, if (r.winner == Engine.ARIA2) "aria2" else "native")
            .putLong(K_BPS, maxOf(r.aria2Bps, r.nativeBps))
            .apply()
    }

    fun clearLegacyResult(ctx: Context) {
        val prefs = ctx.getSharedPreferences("grabber_prefs", 0)
        if (!prefs.getBoolean("invalid_speedtest_cleared_v2", false)) {
            prefs.edit().remove(K_ENGINE).remove(K_BPS)
                .putBoolean("invalid_speedtest_cleared_v2", true).apply()
        }
    }

    /** Runs both engines independently and returns the measurement. Blocking: call on IO. */
    fun run(ctx: Context): Result {
        Ytdlp.initMedia(ctx)
        val limit = 6L * 1024 * 1024 // 6 MB progressive 360p stream
        val dir = File(ctx.cacheDir, "speedtest").apply { mkdirs() }
        val aria = measure(ctx, dir, useAria2 = true, limit)
        val native = measure(ctx, dir, useAria2 = false, limit)
        val winner = if (aria >= native) Engine.ARIA2 else Engine.NATIVE
        val best = maxOf(aria, native)
        val note = "aria2c ${human(aria)}/s · built-in ${human(native)}/s → " +
            (if (winner == Engine.ARIA2) "aria2c" else "built-in") +
            if (best in 1..299_999) " · slow link detected" else ""
        val result = Result(aria, native, winner, note)
        if (best > 0) remember(ctx, result)
        return result
    }

    private fun measure(ctx: Context, dir: File, useAria2: Boolean, limit: Long): Long {
        val out = File(dir, "st-${useAria2}-%(id)s.%(ext)s")
        runCatching { dir.listFiles()?.forEach { it.delete() } }
        val req = YoutubeDLRequest(TEST_URL).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--no-cache-dir")
            addOption("--socket-timeout", "10")
            addOption("-f", "18/b[height<=360]/b")
            addOption("--max-filesize", limit.toString())
            addOption("-o", out.absolutePath)
        }
        val ca = File(ctx.noBackupFilesDir, "youtubedl-android/packages/python/usr/etc/tls/cert.pem")
        if (useAria2 && Ytdlp.aria2Path.isNotEmpty()) {
            req.addOption("--downloader", Ytdlp.aria2Path)
            val caArg = if (ca.isFile) " --ca-certificate=${ca.absolutePath}" else ""
            req.addOption(
                "--downloader-args",
                "aria2c:-x 16 -s 16 -k 1M --min-split-size=1M --stream-piece-selector=geom --file-allocation=none --console-log-level=error$caArg"
            )
        } else {
            req.addOption("--concurrent-fragments", "16")
            req.addOption("-N", "16")
        }
        val started = System.currentTimeMillis()
        val ok = runCatching {
            YoutubeDL.getInstance().execute(req, "speedtest-${if (useAria2) "a" else "n"}")
            true
        }.getOrDefault(false)
        val ms = (System.currentTimeMillis() - started).coerceAtLeast(1)
        val bytes = dir.listFiles()?.sumOf { it.length() } ?: 0L
        runCatching { dir.listFiles()?.forEach { it.delete() } }
        Diag.add("speedtest", "${if (useAria2) "aria2" else "native"}: ok=$ok ${bytes}B in ${ms}ms")
        if (!ok || bytes <= 0) return 0
        return bytes * 1000 / ms
    }

    private fun human(n: Long): String = when {
        n >= 1_000_000 -> "%.2f MB".format(n / 1_000_000.0)
        n >= 1_000 -> "%.0f kB".format(n / 1_000.0)
        else -> "$n B"
    }
}
