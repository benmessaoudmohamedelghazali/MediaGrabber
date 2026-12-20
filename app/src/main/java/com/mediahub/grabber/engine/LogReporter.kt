package com.mediahub.grabber.engine

import android.content.Context
import android.os.Build
import com.mediahub.grabber.BuildConfig
import com.mediahub.grabber.BuildInfo
import com.mediahub.grabber.Diag
import com.mediahub.grabber.DiagnosticRedaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

/** A redacted report prepared locally and held only until the user confirms or dismisses it. */
class PreparedLogReport internal constructor(
    val preview: String,
    internal val payload: String
)

/**
 * User-triggered remote log reporter.
 *
 * Reports are prepared locally and redacted before the preview is shown. Network
 * delivery is a separate operation so callers must obtain explicit confirmation
 * before submitting the prepared payload.
 */
object LogReporter {

    val isConfigured: Boolean
        get() = BuildConfig.LOG_WEBHOOK_URL.startsWith("https://")

    suspend fun prepareReport(ctx: Context, note: String = ""): Result<PreparedLogReport> = withContext(Dispatchers.IO) {
        capture {
            require(isConfigured) { "Remote log webhook is not configured in this build." }
            val appVersion = "v${BuildInfo.version} (vc${BuildInfo.code})"
            val device = "${Build.MANUFACTURER} ${Build.MODEL}"
            val android = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
            val redactedNote = DiagnosticRedaction.redact(note).take(300)
            val redactedLog = DiagnosticRedaction.redact(Diag.dump(ctx)).takeLast(3500)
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
                append("Redacted diagnostics:\n").append(redactedLog.ifEmpty { "(no diagnostics available)" })
            }
            PreparedLogReport(preview = preview, payload = payload)
        }
    }

    suspend fun submitReport(report: PreparedLogReport): Result<Unit> = withContext(Dispatchers.IO) {
        capture {
            val url = BuildConfig.LOG_WEBHOOK_URL.trim()
            require(url.startsWith("https://")) { "Remote log webhook is not configured in this build." }
            val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8000
                readTimeout = 10000
                instanceFollowRedirects = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("User-Agent", "MediaGrabber/${BuildInfo.version}")
            }
            try {
                conn.outputStream.use { it.write(report.payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                check(code in 200..302) { "Server returned HTTP $code" }
            } finally {
                conn.disconnect()
            }
            Unit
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
