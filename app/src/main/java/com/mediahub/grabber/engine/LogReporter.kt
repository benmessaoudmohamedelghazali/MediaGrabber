package com.mediahub.grabber.engine

import android.content.Context
import android.os.Build
import com.mediahub.grabber.BuildConfig
import com.mediahub.grabber.BuildInfo
import com.mediahub.grabber.Diag
import com.mediahub.grabber.DiagnosticRedaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

/**
 * User-triggered remote log reporter.
 *
 * Sends ONLY when the user explicitly taps "Push logs" in Settings and confirms.
 * Posts redacted diagnostics (never raw URLs, credentials, or IP addresses) to
 * the maintainer's Google Apps Script Web App URL, which relays it to Telegram
 * and logs the report in Google Sheets.
 */
object LogReporter {

    val isConfigured: Boolean
        get() = BuildConfig.LOG_WEBHOOK_URL.startsWith("https://")

    suspend fun pushLog(ctx: Context, note: String = ""): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val url = BuildConfig.LOG_WEBHOOK_URL.trim()
            require(url.startsWith("https://")) { "Remote log webhook is not configured in this build." }

            val redactedLog = DiagnosticRedaction.redact(Diag.dump(ctx)).takeLast(3500)
            val payload = JSONObject().apply {
                put("app_version", "v${BuildInfo.version} (vc${BuildInfo.code})")
                put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                put("android", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                put("note", DiagnosticRedaction.redact(note).take(300))
                put("log", redactedLog)
            }.toString()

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
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                check(code in 200..302) { "Server returned HTTP $code" }
            } finally {
                conn.disconnect()
            }
        }
    }
}
