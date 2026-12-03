package com.mediahub.grabber.engine

import android.app.Activity
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mediahub.grabber.BuildConfig
import com.mediahub.grabber.BuildInfo
import kotlinx.coroutines.Dispatchers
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

    private const val PREFS = "grabber_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_SKIPPED_VER = "skipped_version"
    private const val CHECK_INTERVAL_MS = 60_000L // 1 minute (live)

    suspend fun checkForUpdate(
        activity: Activity,
        force: Boolean = false
    ): ReleaseInfo? = withContext(Dispatchers.IO) {
        val repo = BuildConfig.GITHUB_REPO.trim().trim('/')
        if (repo.isEmpty() || !repo.contains('/')) return@withContext null

        val prefs = activity.getSharedPreferences(PREFS, 0)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL_MS) {
            return@withContext null
        }

        val release = fetchLatestRelease(repo) ?: return@withContext null
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()

        if (!isNewer(release.version, BuildInfo.version)) return@withContext null
        if (!force && prefs.getString(KEY_SKIPPED_VER, "") == release.version) return@withContext null
        release
    }

    fun showUpdateDialog(activity: Activity, release: ReleaseInfo) {
        if (activity.isFinishing || activity.isDestroyed) return
        val notes = release.notes.trim().ifEmpty { "Bug fixes, speed improvements, and engine updates." }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Update available · v${release.version}")
            .setMessage("You are on v${BuildInfo.version}.\n\n$notes")
            .setPositiveButton("Update now") { _, _ ->
                if (release.apkUrl.isNotEmpty()) {
                    downloadAndInstall(activity, release)
                } else {
                    openBrowser(activity, release.htmlUrl)
                }
            }
            .setNeutralButton("Release page") { _, _ -> openBrowser(activity, release.htmlUrl) }
            .setNegativeButton("Later") { _, _ ->
                activity.getSharedPreferences(PREFS, 0).edit()
                    .putString(KEY_SKIPPED_VER, release.version)
                    .apply()
            }
            .show()
    }

    private fun downloadAndInstall(activity: Activity, release: ReleaseInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            MaterialAlertDialogBuilder(activity)
                .setTitle("Allow app installs")
                .setMessage("Enable \"Install unknown apps\" for Media Grabber, then tap Update again.")
                .setPositiveButton("Open settings") { _, _ ->
                    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                        data = Uri.parse("package:${activity.packageName}")
                    }
                    activity.startActivity(intent)
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val progressDialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Downloading v${release.version}…")
            .setMessage("Starting download…")
            .setCancelable(false)
            .show()

        Thread {
            val result = runCatching {
                val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val apkUri = URI(release.apkUrl)
                require(apkUri.scheme.equals("https", true) && !apkUri.host.isNullOrBlank()) { "HTTPS required" }
                val conn = (apkUri.toURL().openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 20_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "MediaGrabber/${BuildInfo.version}")
                }
                val outFile = File.createTempFile("MediaGrabber-update-", ".apk", dir)
                try {
                    require(conn.responseCode in 200..299) { "Update download failed" }
                    require(conn.url.protocol.equals("https", true)) { "Insecure redirect rejected" }
                    val total = conn.contentLengthLong
                    require(total <= MAX_APK_BYTES) { "Update too large" }
                    var downloaded = 0L
                    conn.inputStream.use { input ->
                        outFile.outputStream().use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                require(downloaded <= MAX_APK_BYTES) { "Update too large" }
                                if (total > 0) {
                                    val pct = (downloaded * 100 / total).toInt().coerceIn(0, 100)
                                    activity.runOnUiThread {
                                        progressDialog.setMessage("Downloading… $pct%")
                                    }
                                }
                            }
                        }
                    }
                    require(total <= 0 || downloaded == total) { "Incomplete update" }
                    verifyApk(activity, outFile)
                } catch (e: Exception) {
                    outFile.delete()
                    throw e
                } finally {
                    conn.disconnect()
                }
                outFile
            }

            activity.runOnUiThread {
                runCatching { progressDialog.dismiss() }
                result.onSuccess { apkFile ->
                    val uri = FileProvider.getUriForFile(
                        activity,
                        "${activity.packageName}.fileprovider",
                        apkFile
                    )
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { activity.startActivity(install) }
                        .onFailure { openBrowser(activity, release.htmlUrl) }
                }.onFailure {
                    openBrowser(activity, release.htmlUrl)
                }
            }
        }.start()
    }

    private const val MAX_APK_BYTES = 250L * 1024 * 1024

    /** Fail closed before exposing an APK to the installer. Android still verifies it again. */
    private fun verifyApk(activity: Activity, file: File) {
        val pm = activity.packageManager
        @Suppress("DEPRECATION")
        val candidate = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("Invalid APK")
        @Suppress("DEPRECATION")
        val installed = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val expected = installed.signingInfo?.apkContentsSigners.orEmpty().map { it.toByteArray() }
        val actual = candidate.signingInfo?.apkContentsSigners.orEmpty().map { it.toByteArray() }
        // Deliberately reject signing-key rotation until lineage policy is explicitly supported.
        require(UpdatePolicy.accepts(activity.packageName, installed.longVersionCode, expected,
            candidate.packageName, candidate.longVersionCode, actual)) { "Update identity/version rejected" }
    }

    private fun openBrowser(activity: Activity, url: String) {
        if (runCatching { URI(url).scheme.equals("https", true) }.getOrDefault(false)) {
            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }
    }

    private fun fetchLatestRelease(repo: String): ReleaseInfo? = runCatching {
        val conn = (URI("https://api.github.com/repos/$repo/releases/latest").toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 5000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MediaGrabber/${BuildInfo.version}")
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name").removePrefix("v").trim()
            if (tag.isEmpty()) return@runCatching null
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
    }.getOrNull()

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
