package com.mediahub.grabber.engine

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mediahub.grabber.BuildConfig
import com.mediahub.grabber.BuildInfo
import com.mediahub.grabber.DiagnosticRedaction
import com.mediahub.grabber.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Checks GitHub Releases for a newer version and offers an in-app one-tap
 * APK download + Android package installer launch.
 */
object AppUpdater {

    data class ReleaseInfo(
        val version: String,
        val notes: String,
        val apkUrl: String,
        val htmlUrl: String
    )

    sealed class CheckResult {
        data class Available(val release: ReleaseInfo) : CheckResult()
        object UpToDate : CheckResult()
        data class Failed(val detail: String) : CheckResult()
    }

    private const val PREFS = "grabber_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_SKIPPED_VER = "skipped_version"
    private const val CHECK_INTERVAL_MS = 60_000L // 1 minute (live)

    suspend fun checkForUpdate(
        context: Context,
        force: Boolean = false
    ): CheckResult = withContext(Dispatchers.IO) {
        try {
            val repo = BuildConfig.GITHUB_REPO.trim().trim('/')
            require(repo.isNotEmpty() && repo.contains('/')) { "Update repository is not configured" }

            val prefs = context.applicationContext.getSharedPreferences(PREFS, 0)
            val now = System.currentTimeMillis()
            if (!force && now - prefs.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL_MS) {
                return@withContext CheckResult.UpToDate
            }

            val release = fetchLatestRelease(repo)
            prefs.edit().putLong(KEY_LAST_CHECK, now).apply()

            if (!isNewer(release.version, BuildInfo.version) ||
                (!force && prefs.getString(KEY_SKIPPED_VER, "") == release.version)
            ) {
                CheckResult.UpToDate
            } else {
                CheckResult.Available(release)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CheckResult.Failed(DiagnosticRedaction.redact(e.message ?: e.javaClass.simpleName))
        }
    }

    fun showUpdateDialog(
        activity: Activity,
        release: ReleaseInfo,
        onUpdateRequested: (ReleaseInfo) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val notes = release.notes.trim().ifEmpty { activity.getString(R.string.app_update_notes_fallback) }
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.app_update_available_title, release.version))
            .setMessage(activity.getString(R.string.app_update_you_are_on, BuildInfo.version, notes))
            .setPositiveButton(R.string.app_update_now) { _, _ ->
                if (release.apkUrl.isNotEmpty()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        !activity.packageManager.canRequestPackageInstalls()
                    ) {
                        requestInstallPermission(activity)
                    } else {
                        onUpdateRequested(release)
                    }
                } else {
                    openReleasePage(activity, release.htmlUrl)
                }
            }
            .setNeutralButton(R.string.app_update_release_page) { _, _ -> openReleasePage(activity, release.htmlUrl) }
            .setNegativeButton(R.string.app_update_later) { _, _ ->
                activity.getSharedPreferences(PREFS, 0).edit()
                    .putString(KEY_SKIPPED_VER, release.version)
                    .apply()
            }
            .show()
    }

    private fun requestInstallPermission(activity: Activity) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.app_update_allow_installs_title)
            .setMessage(R.string.app_update_allow_installs_message)
            .setPositiveButton(R.string.app_update_open_settings) { _, _ ->
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${activity.packageName}")
                }
                activity.startActivity(intent)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    suspend fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (Int) -> Unit
    ): File = runInterruptible(Dispatchers.IO) {
        val appContext = context.applicationContext
        val dir = File(appContext.cacheDir, "updates")
        require((dir.isDirectory || dir.mkdirs()) && dir.isDirectory) { "Could not create update cache" }
        val apkUri = URI(release.apkUrl)
        require(apkUri.scheme.equals("https", true) && !apkUri.host.isNullOrBlank()) { "HTTPS required" }
        val conn = (apkUri.toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MediaGrabber/${BuildInfo.version}")
        }
        var outFile: File? = null
        try {
            require(conn.responseCode in 200..299) { "Update download failed" }
            require(conn.url.protocol.equals("https", true)) { "Insecure redirect rejected" }
            val total = conn.contentLengthLong
            require(total <= MAX_APK_BYTES) { "Update too large" }
            val apkFile = File.createTempFile("MediaGrabber-update-", ".apk", dir)
            outFile = apkFile
            var downloaded = 0L
            conn.inputStream.use { input ->
                apkFile.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException("Update download cancelled")
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        require(downloaded <= MAX_APK_BYTES) { "Update too large" }
                        if (total > 0) {
                            onProgress((downloaded * 100 / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            require(total <= 0 || downloaded == total) { "Incomplete update" }
            verifyApk(appContext, apkFile)
            apkFile
        } catch (e: Exception) {
            outFile?.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    fun install(activity: Activity, file: File): Boolean {
        if (activity.isFinishing || activity.isDestroyed || !file.isFile) return false
        return runCatching {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                file
            )
            val install = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(install)
        }.isSuccess
    }

    private const val MAX_APK_BYTES = 250L * 1024 * 1024

    /** Fail closed before exposing an APK to the installer. Android still verifies it again. */
    private fun verifyApk(context: Context, file: File) {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val candidate = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("Invalid APK")
        @Suppress("DEPRECATION")
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val expected = installed.signingInfo?.apkContentsSigners.orEmpty().map { it.toByteArray() }
        val actual = candidate.signingInfo?.apkContentsSigners.orEmpty().map { it.toByteArray() }
        // Deliberately reject signing-key rotation until lineage policy is explicitly supported.
        require(UpdatePolicy.accepts(context.packageName, installed.longVersionCode, expected,
            candidate.packageName, candidate.longVersionCode, actual)) { "Update identity/version rejected" }
    }

    fun openReleasePage(activity: Activity, url: String) {
        if (runCatching { URI(url).scheme.equals("https", true) }.getOrDefault(false)) {
            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }
    }

    private fun fetchLatestRelease(repo: String): ReleaseInfo {
        val conn = (URI("https://api.github.com/repos/$repo/releases/latest").toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 5000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MediaGrabber/${BuildInfo.version}")
        }
        try {
            require(conn.responseCode in 200..299) { "GitHub Releases returned HTTP ${conn.responseCode}" }
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name").removePrefix("v").trim()
            require(tag.isNotEmpty()) { "GitHub Releases returned no version tag" }
            val body = json.optString("body")
            val htmlUrl = json.optString("html_url")
            var apkUrl = ""
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url")
                        break
                    }
                }
            }
            ReleaseInfo(tag, body, apkUrl, htmlUrl)
        } finally {
            conn.disconnect()
        }
    }

    fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split('.').map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val l = local.split('.').map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val max = maxOf(r.size, l.size)
        for (i in 0 until max) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }
}
