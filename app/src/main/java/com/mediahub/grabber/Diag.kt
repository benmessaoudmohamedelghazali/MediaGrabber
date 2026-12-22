package com.mediahub.grabber

import android.content.Context
import androidx.core.util.AtomicFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * On-device diagnostic log.
 *
 * Keeps the last [LineRing.MAX_LOG_LINES] redacted lines in memory and mirrors them to
 * private app storage so a log survives process death (e.g. Android reclaiming the app
 * while a download runs). Disk writes are coalesced on a single worker thread so logging
 * on hot paths never blocks the caller or hammers storage.
 */
object Diag {

    private const val LOG_FILE = "diag-history.log"
    private val ring = LineRing(LineRing.MAX_LOG_LINES)
    private val lock = Any()
    private val diskLock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "diag-log-writer").apply { isDaemon = true }
    }
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var started = System.currentTimeMillis()
    @Volatile private var loaded = false
    @Volatile private var dirty = false
    @Volatile private var writeScheduled = false

    private fun fileFor(ctx: Context): File = File(ctx.applicationContext.filesDir, LOG_FILE)

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        appContextRef.set(app)
        Thread({ ensureLoaded(app) }, "diag-log-load").apply {
            isDaemon = true
            start()
        }
    }

    private fun ensureLoaded(ctx: Context) {
        synchronized(diskLock) {
            if (loaded) return
            val loadedLines = mutableListOf<String>()
            runCatching {
                val f = fileFor(ctx)
                if (f.exists()) {
                    AtomicFile(f).openRead().bufferedReader(Charsets.UTF_8).useLines { seq ->
                        seq.filter { it.isNotBlank() }.forEach { loadedLines.add(it) }
                    }
                }
            }
            synchronized(lock) {
                // Older persisted lines come before lines already logged in this new process.
                val fresh = ring.snapshot()
                ring.clear()
                ring.addAll(loadedLines)
                ring.addAll(fresh)
            }
            loaded = true
        }
    }

    private fun schedulePersist(ctx: Context) {
        synchronized(lock) {
            dirty = true
            if (writeScheduled) return
            writeScheduled = true
        }
        val app = ctx.applicationContext
        try {
            ioExecutor.execute {
                Thread.sleep(1500L)
                flushToDisk(app)
            }
        } catch (_: Throwable) {
            synchronized(lock) { writeScheduled = false }
        }
    }

    private fun flushToDisk(ctx: Context) {
        ensureLoaded(ctx)
        val snapshot: List<String>
        synchronized(lock) {
            snapshot = ring.snapshot()
            dirty = false
            writeScheduled = false
        }
        runCatching {
            val f = fileFor(ctx)
            val af = AtomicFile(f)
            var stream = af.startWrite()
            try {
                val writer = java.io.OutputStreamWriter(stream, Charsets.UTF_8)
                for (line in snapshot) writer.append(line).append('\n')
                writer.flush()
                af.finishWrite(stream)
            } catch (t: Throwable) {
                runCatching { af.failWrite(stream) }
            }
        }
    }

    /** Force pending buffered lines onto disk immediately (e.g. on pause / before sharing). */
    fun flush(ctx: Context) {
        ensureLoaded(ctx.applicationContext)
        flushToDisk(ctx.applicationContext)
    }

    fun add(tag: String, msg: String) {
        val entry: String
        synchronized(lock) {
            val t = System.currentTimeMillis() - started
            entry = "${fmt.format(Date())}  +${t}ms  ${DiagnosticRedaction.redact(tag)}: ${DiagnosticRedaction.redact(msg)}"
            ring.add(entry)
        }
        // Persist via the registered app context (set by Diag.attach / dump / entries).
        appContextRef.get()?.let { schedulePersist(it) }
    }

    private val appContextRef = java.util.concurrent.atomic.AtomicReference<Context?>()

    /** Call once from Application to enable cross-restart persistence. */
    fun attach(ctx: Context) {
        val app = ctx.applicationContext
        appContextRef.set(app)
        init(app)
    }

    fun lineCount(ctx: Context? = null): Int {
        ctx?.let { appContextRef.set(it.applicationContext); ensureLoaded(it.applicationContext) }
        synchronized(lock) { return ring.size }
    }

    fun entries(ctx: Context? = null): List<String> {
        ctx?.let { appContextRef.set(it.applicationContext); ensureLoaded(it.applicationContext) }
        synchronized(lock) { return ring.snapshot() }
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

    fun dump(ctx: Context): String = buildString {
        appContextRef.set(ctx.applicationContext)
        ensureLoaded(ctx.applicationContext)
        appendHeader()
        val all = synchronized(lock) { ring.snapshot() }
        all.forEach { appendLine(it) }
    }

    private fun StringBuilder.appendHeader() {
        appendLine("Media Grabber ${BuildInfo.version} · vc${BuildInfo.code}")
        appendLine("yt-dlp ${Ytdlp.version.ifEmpty { "?" }} · ${if (Native.isNative()) Native.version() else "kotlin core"}")
        appendLine("android ${android.os.Build.VERSION.RELEASE} (api ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MODEL}")
        appendLine("engine: ${Ytdlp.warmStats}")
        appendLine("ffmpeg=${Ytdlp.ffmpegReady} aria2=${Ytdlp.ariaReady}")
        appendLine("------ log (${LineRing.MAX_LOG_LINES} max lines) ------")
    }
}

/** Version constants backed directly by Gradle BuildConfig. */
object BuildInfo {
    val version: String get() = BuildConfig.VERSION_NAME
    val code: Int get() = BuildConfig.VERSION_CODE
    val commit: String get() = BuildConfig.BUILD_COMMIT
    val isDebug: Boolean get() = BuildConfig.DEBUG

    /** Human-readable build identity, e.g. "6.0.0 (96) · 1a2b3c4d5e6f". */
    fun display(): String = "$version ($code) · $commit"
}
