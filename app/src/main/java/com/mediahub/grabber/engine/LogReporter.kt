package com.mediahub.grabber.engine

import android.content.Context
import android.os.Build
import com.mediahub.grabber.BuildConfig
import com.mediahub.grabber.BuildInfo
import com.mediahub.grabber.Diag
import com.mediahub.grabber.DiagnosticRedaction
import com.mediahub.grabber.LineRing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A redacted report prepared locally and held only until the user confirms or dismisses it.
 * [payload] contains the FULL redacted log (up to 10,000 lines), while [preview] is a
 * bounded excerpt for fast rendering inside a dialog TextView.
 */
class PreparedLogReport internal constructor(
    val preview: String,
    internal val payload: String,
    val fullLog: String = ""
)

/**
 * User-triggered remote log reporter.
 *
 * Reports are prepared locally and redacted before the preview is shown. Network
 * delivery is a separate operation so callers must obtain explicit confirmation
 * before submitting the prepared payload.
 */
object LogReporter {

    /** Bundled Apps Script endpoint so release builds work even when LOG_WEBHOOK_URL is blank. */
    const val DEFAULT_SCRIPT_URL =
        "https://script.google.com/macros/s/AKfycbz7jqQTJk5OwbuktcHRLX8wv7b2Wuz4VRzX0Mzcgi9dAUipDNpsEebihWUOyJ0EPv7f2A/exec"

    fun webhookUrl(): String = BuildConfig.LOG_WEBHOOK_URL.trim().ifEmpty { DEFAULT_SCRIPT_URL }

    val isConfigured: Boolean
        get() = webhookUrl().startsWith("https://")

    /** Writes the full redacted log to cache/logs/ for sharing as a .txt via FileProvider. */
    fun exportFullLog(ctx: Context, fullLog: String): File {
        val dir = File(ctx.applicationContext.cacheDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(dir, "MediaGrabber-${BuildInfo.version}-$stamp.txt")
        out.writeText(fullLog, Charsets.UTF_8)
        // Keep at most 8 exported files so repeated exports never fill cache storage.
        dir.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(8)
            ?.forEach { runCatching { it.delete() } }
        return out
    }

    suspend fun prepareReport(ctx: Context, note: String = ""): Result<PreparedLogReport> = withContext(Dispatchers.IO) {
        capture {
            require(isConfigured) { "Remote log webhook is not configured in this build." }
            Diag.flush(ctx.applicationContext)
            val appVersion = "v${BuildInfo.version} (vc${BuildInfo.code})"
            val device = "${Build.MANUFACTURER} ${Build.MODEL}"
            val android = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
            val redactedNote = DiagnosticRedaction.redact(note).take(300)
            // Full redacted log is included in the payload and for local copy/share — never truncated to 3500 chars.
            // Diag entries are redacted at ingest and re-run through DiagnosticRedaction (idempotent) to be certain.
            val rawLog = Diag.dump(ctx)
            val allLines = rawLog.lineSequence().map { DiagnosticRedaction.redact(it) }.toList()
            val redactedLog = allLines.joinToString("\n")
            val tail = allLines.takeLast(60).joinToString("\n")
            val shownLines = (allLines.size - 6).coerceAtLeast(0)
            val payload = JSONObject().apply {
                put("app_version", appVersion)
                put("device", device)
                put("android", android)
                put("note", redactedNote)
                put("log", redactedLog)
            }.toString()
            val preview = buildString {
                append("App: ").append(appVersion).append('\n')
                append("Device: ").append(device).append('\n')
                append("Android: ").append(android).append('\n')
                append("Note: ").append(redactedNote.ifEmpty { "(none)" }).append("\n\n")
                append("Redacted log: ").append(shownLines).append(" lines (max kept: ")
                    .append(LineRing.MAX_LOG_LINES).append(")\n")
                if (shownLines > 60) {
                    append("(Showing last 60 below. Use Copy all, Share .txt or Open viewer for every line.)\n")
                }
                append("------\n")
                append(tail.ifEmpty { "(no diagnostics yet)" })
            }
            PreparedLogReport(preview = preview, payload = payload, fullLog = redactedLog)
        }
    }

    suspend fun submitReport(report: PreparedLogReport): Result<Unit> = withContext(Dispatchers.IO) {
        capture {
            val initial = webhookUrl()
            require(initial.startsWith("https://")) { "Remote log webhook is not configured in this build." }
            val body = report.payload.toByteArray(Charsets.UTF_8)
            // Apps Script replies 302 to script.googleusercontent.com. Default HttpURLConnection
            // converts that hop into a GET and drops the JSON body, so follow redirects manually as POST.
            var current = URI(initial).toURL()
            var hops = 0
            while (true) {
                val conn = (current.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 20000
                    readTimeout = 90000
                    instanceFollowRedirects = false
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("User-Agent", "MediaGrabber/${BuildInfo.version}")
                }
                try {
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                    val code = conn.responseCode
                    if (code in 200..299) return@capture Unit
                    if (code in setOf(301, 302, 303, 307, 308) && hops < 4) {
                        val loc = conn.getHeaderField("Location")
                        check(!loc.isNullOrBlank()) { "Redirect without Location (HTTP $code)" }
                        val next = current.toURI().resolve(loc).toURL()
                        check(next.protocol.equals("https", ignoreCase = true)) { "Insecure redirect target" }
                        current = next
                        hops++
                        continue
                    }
                    throw IllegalStateException("Server returned HTTP $code")
                } finally {
                    conn.disconnect()
                }
            }
        }
    }

    private inline fun <T> capture(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
}
