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
        val winner: Engine?,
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
        if (r.winner == null || maxOf(r.aria2Bps, r.nativeBps) <= 0) return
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
    @Synchronized fun run(ctx: Context): Result {
        Ytdlp.initMedia(ctx)
        val limit = 6L * 1024 * 1024 // 6 MB progressive 360p stream
        val dir = File(ctx.cacheDir, "speedtest").apply { mkdirs() }
        val aria = measure(ctx, dir, useAria2 = true, limit)
        val native = measure(ctx, dir, useAria2 = false, limit)
        val result = evaluate(aria, native)
        if (result.winner != null) remember(ctx, result)
        return result
    }

    fun evaluate(aria: Long, native: Long): Result {
        val winner = when {
            maxOf(aria, native) <= 0 -> null
            aria >= native -> Engine.ARIA2
            else -> Engine.NATIVE
        }
        val note = if (winner == null) "Benchmark could not measure either engine — previous choice unchanged"
            else "aria2c ${human(aria)}/s · built-in ${human(native)}/s → " +
                (if (winner == Engine.ARIA2) "aria2c" else "built-in") +
                if (maxOf(aria, native) in 1..299_999) " · slow link detected" else ""
        return Result(aria, native, winner, note)
    }

    private fun measure(ctx: Context, dir: File, useAria2: Boolean, limit: Long): Long {
        if (useAria2 && !Ytdlp.ariaReady) return 0
        val out = File(dir, "st-${useAria2}-%(id)s.%(ext)s")
        runCatching { dir.listFiles()?.forEach { it.delete() } }
        val req = YoutubeDLRequest(TEST_URL).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--cache-dir", Ytdlp.extractionCacheDir(ctx))
            addOption("--socket-timeout", "10")
            addOption("-f", "18/b[height<=360]/b")
            addOption("--retries", "0")
            addOption("--fragment-retries", "0")
            addOption("--newline")
            addOption("--progress-template", "download:[sample]bytes=%(progress.downloaded_bytes)d")
            addOption("-o", out.absolutePath)
        }
        val ca = File(ctx.noBackupFilesDir, "youtubedl-android/packages/python/usr/etc/tls/cert.pem")
        if (useAria2 && Ytdlp.aria2Path.isNotEmpty()) {
            req.addOption("--downloader", Ytdlp.aria2Path)
            val caArg = if (ca.isFile) " --ca-certificate=${ca.absolutePath}" else ""
            req.addOption(
                "--downloader-args",
                "aria2c:-x 16 -s 16 -k 1M --min-split-size=1M --stream-piece-selector=geom --file-allocation=none --async-dns=false --console-log-level=error --summary-interval=1 --show-console-readout=true$caArg"
            )
        } else {
            req.addOption("--concurrent-fragments", "16")
            req.addOption("-N", "16")
        }
        val id = "speedtest-${java.util.UUID.randomUUID()}"
        val started = System.nanoTime()
        val sampler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        val sample = BenchmarkSample(limit)
        val downloaded = java.util.concurrent.atomic.AtomicLong(0)
        fun bytes(): Long = downloaded.get()
        val watcher = sampler.scheduleAtFixedRate({
            val stop = sample.observe(bytes(), (System.nanoTime() - started) / 1_000_000)
            if (stop) runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
        }, 0, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        try {
            val ok = runCatching {
                YoutubeDL.getInstance().execute(req, id) { _, _, line ->
                    BenchmarkTelemetry.bytes(line.orEmpty())?.let { measured ->
                        downloaded.updateAndGet { maxOf(it, measured) }
                    }
                    kotlin.Unit
                }
                true
            }.getOrDefault(false)
            val elapsed = (System.nanoTime() - started) / 1_000_000
            sample.observe(bytes(), elapsed)
            return sample.bps(ok, elapsed).also {
                Diag.add("speedtest", "${if (useAria2) "aria2" else "native"}: $it B/s")
            }
        } finally {
            watcher.cancel(true)
            sampler.shutdownNow()
            runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
            runCatching { dir.listFiles()?.forEach { it.delete() } }
        }
    }

    private fun human(n: Long): String = when {
        n >= 1_000_000 -> "%.2f MB".format(n / 1_000_000.0)
        n >= 1_000 -> "%.0f kB".format(n / 1_000.0)
        else -> "$n B"
    }
}
