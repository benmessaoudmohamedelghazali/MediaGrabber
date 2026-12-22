package com.mediahub.grabber

import com.mediahub.grabber.data.downloads.DownloadRepositories

import android.content.Context
import android.content.SharedPreferences
import androidx.documentfile.provider.DocumentFile

object Prefs {

    private const val FILE = "grabber_prefs"
    private const val K_TREE = "download_tree"
    private const val K_FOLDER_LABEL = "download_label"
    private const val K_ASK_LINK = "ask_on_link"
    private const val K_WATCH_CLIP = "watch_clip"
    private const val K_HISTORY = "keep_history"
    private const val K_MP3_DEFAULT = "mp3_default"
    private const val K_PARALLEL = "parallel_downloads"
    private const val K_LIMIT_KBPS = "limit_kbps"
    private const val K_AVOID_THROTTLE = "avoid_throttle"
    private const val K_WIFI_ONLY = "wifi_only"
    private const val K_EMBED_SUBS = "embed_subs"
    private const val K_EMBED_THUMB = "embed_thumb"
    private const val K_SPONSORBLOCK = "sponsor_block"
    private const val K_ENGINE_CHECK = "last_engine_check_ms"
    private const val K_ENGINE_MODE = "engine_mode"
    private const val K_TELEGRAM_DISMISSED = "telegram_prompt_dismissed"
    private const val K_PALETTE = "accent_palette"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private const val K_DLP_VERSION = "dlpVersion"
    private const val YTDL_SHARED_PREFS = "youtubedl-android"

    /** Version marker in SharedPrefsHelper's store (`youtubedl-android` -> `dlpVersion`), mirrored in `Prefs`. */
    fun dlpVersion(ctx: Context): String {
        val app = ctx.applicationContext
        return app.getSharedPreferences(YTDL_SHARED_PREFS, Context.MODE_PRIVATE).getString(K_DLP_VERSION, null)
            ?: (sp(app).getString(K_DLP_VERSION, "") ?: "")
    }

    /** Writes `dlpVersion` to BOTH SharedPrefsHelper's store and `Prefs`'s store (local only, never network). */
    fun setDlpVersion(ctx: Context, value: String) {
        val app = ctx.applicationContext
        app.getSharedPreferences(YTDL_SHARED_PREFS, Context.MODE_PRIVATE).edit().putString(K_DLP_VERSION, value).apply()
        sp(app).edit().putString(K_DLP_VERSION, value).apply()
    }

    fun treeUri(ctx: Context): String = sp(ctx).getString(K_TREE, "") ?: ""

    fun setTree(ctx: Context, uri: String?, label: String) {
        sp(ctx).edit().putString(K_TREE, uri ?: "").putString(K_FOLDER_LABEL, label).apply()
    }

    fun destinationLabel(ctx: Context): String {
        val uri = treeUri(ctx)
        if (uri.isEmpty()) return "Gallery › MediaGrabber"
        val label = sp(ctx).getString(K_FOLDER_LABEL, "") ?: ""
        if (label.isNotEmpty()) return label
        return DocumentFile.fromTreeUri(ctx, android.net.Uri.parse(uri))?.name ?: "Chosen folder"
    }

    // PR 1: Clipboard watching defaults to off — consent-based
    fun watchClipboard(ctx: Context): Boolean = sp(ctx).getBoolean(K_WATCH_CLIP, true)
    fun setWatchClipboard(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(K_WATCH_CLIP, on).apply()

    fun keepHistory(ctx: Context): Boolean = sp(ctx).getBoolean(K_HISTORY, true)
    fun setKeepHistory(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(K_HISTORY, on).apply()
        DownloadRepositories.queue.load(ctx.applicationContext)
        if (!on) clearDownloadHistory(ctx)
        DownloadRepositories.queue.saveAsync(ctx)
    }

    /**
     * Deletes finished download history entries and Grab's saved Recent links.
     * Never deletes active/queued/paused downloads, downloaded files on disk, or MediaCatalog (Gallery items);
     * clearFinished() also backfills MediaCatalog first so already-published items are protected.
     */
    fun clearDownloadHistory(ctx: Context) {
        val app = ctx.applicationContext
        DownloadRepositories.queue.load(app)
        DownloadRepositories.queue.clearFinished()
        app.getSharedPreferences("next_shell_prefs", Context.MODE_PRIVATE)
            .edit().remove("recent_urls").apply()
        DownloadRepositories.queue.saveAsync(app)
    }

    fun mp3Default(ctx: Context): Boolean = sp(ctx).getBoolean(K_MP3_DEFAULT, false)
    fun setMp3Default(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(K_MP3_DEFAULT, on).apply()

    val LIMITS = 1..10

    fun clampParallel(n: Int): Int = n.coerceIn(LIMITS)

    fun parallelDownloads(ctx: Context): Int = clampParallel(sp(ctx).getInt(K_PARALLEL, 4))
    fun setParallelDownloads(ctx: Context, n: Int) =
        sp(ctx).edit().putInt(K_PARALLEL, clampParallel(n)).apply()

    fun speedLimitKBps(ctx: Context): Int = sp(ctx).getInt(K_LIMIT_KBPS, 0).coerceIn(0, 100_000)
    fun speedLimitBps(ctx: Context): Long = speedLimitKBps(ctx).toLong() * 1024L
    fun setSpeedLimitKBps(ctx: Context, kbps: Int) =
        sp(ctx).edit().putInt(K_LIMIT_KBPS, kbps.coerceIn(0, 100_000)).apply()

    fun avoidThrottling(ctx: Context): Boolean = sp(ctx).getBoolean(K_AVOID_THROTTLE, true)
    fun setAvoidThrottling(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(K_AVOID_THROTTLE, on).apply()

    fun askOnLink(ctx: Context): Boolean = sp(ctx).getBoolean(K_ASK_LINK, false)
    fun setAskOnLink(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_ASK_LINK, on).apply()

    fun wifiOnly(ctx: Context): Boolean = sp(ctx).getBoolean(K_WIFI_ONLY, false)
    fun setWifiOnly(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_WIFI_ONLY, on).apply()

    fun embedSubs(ctx: Context): Boolean = sp(ctx).getBoolean(K_EMBED_SUBS, false)
    fun setEmbedSubs(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_EMBED_SUBS, on).apply()

    fun embedThumbnail(ctx: Context): Boolean = sp(ctx).getBoolean(K_EMBED_THUMB, false)
    fun setEmbedThumbnail(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_EMBED_THUMB, on).apply()

    fun sponsorBlock(ctx: Context): Boolean = sp(ctx).getBoolean(K_SPONSORBLOCK, false)
    fun setSponsorBlock(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_SPONSORBLOCK, on).apply()

    fun engineMode(ctx: Context): String = sp(ctx).getString(K_ENGINE_MODE, "aria2") ?: "aria2"
    fun setEngineMode(ctx: Context, mode: String) = sp(ctx).edit().putString(K_ENGINE_MODE, mode).apply()

    fun telegramPromptDismissed(ctx: Context): Boolean = sp(ctx).getBoolean(K_TELEGRAM_DISMISSED, false)
    fun setTelegramPromptDismissed(ctx: Context, dismissed: Boolean) =
        sp(ctx).edit().putBoolean(K_TELEGRAM_DISMISSED, dismissed).apply()

    fun lastEngineCheckMs(ctx: Context): Long = sp(ctx).getLong(K_ENGINE_CHECK, 0L)
    fun setLastEngineCheckMs(ctx: Context, ms: Long) = sp(ctx).edit().putLong(K_ENGINE_CHECK, ms).apply()

    fun paletteKey(ctx: Context): String = sp(ctx).getString(K_PALETTE, Palettes.DEFAULT) ?: Palettes.DEFAULT
    fun setPaletteKey(ctx: Context, key: String) = sp(ctx).edit().putString(K_PALETTE, key).apply()

    fun browserGrabButton(ctx: Context): Boolean = sp(ctx).getBoolean("browser_grab_button", true)

    fun setBrowserGrabButton(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean("browser_grab_button", on).apply()

    // Alpha 4 UI preview: Next shell on by default; Classic UI stays available via switch.
}
