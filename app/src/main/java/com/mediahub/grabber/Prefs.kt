package com.mediahub.grabber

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
    private const val K_ENGINE_FAILURES = "engine_update_failures"
    private const val K_ENGINE_RETRY_AT = "engine_update_retry_at_ms"
    private const val K_ENGINE_UPDATE_STATUS = "engine_update_status"
    private const val K_ENGINE_MODE = "engine_mode"
    private const val K_TELEGRAM_DISMISSED = "telegram_prompt_dismissed"
    private const val K_PALETTE = "accent_palette"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun treeUri(ctx: Context): String = sp(ctx).getString(K_TREE, "") ?: ""

    fun setTree(ctx: Context, uri: String?, label: String) {
        sp(ctx).edit().putString(K_TREE, uri ?: "").putString(K_FOLDER_LABEL, label).apply()
    }

    fun destinationLabel(ctx: Context): String {
        val uri = treeUri(ctx)
        if (uri.isEmpty()) return ctx.getString(R.string.default_destination)
        val label = sp(ctx).getString(K_FOLDER_LABEL, "") ?: ""
        if (label.isNotEmpty()) return label
        return DocumentFile.fromTreeUri(ctx, android.net.Uri.parse(uri))?.name ?: ctx.getString(R.string.chosen_folder)
    }

    fun watchClipboard(ctx: Context): Boolean = sp(ctx).getBoolean(K_WATCH_CLIP, true)
    fun setWatchClipboard(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(K_WATCH_CLIP, on).apply()

    fun keepHistory(ctx: Context): Boolean = sp(ctx).getBoolean(K_HISTORY, true)
    fun setKeepHistory(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(K_HISTORY, on).apply()
        JobQueue.load(ctx.applicationContext)
        if (!on) JobQueue.clearFinished()
        JobQueue.saveAsync(ctx)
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
    fun engineUpdateRetryAtMs(ctx: Context): Long = sp(ctx).getLong(K_ENGINE_RETRY_AT, 0L)
    fun engineUpdateFailures(ctx: Context): Int = sp(ctx).getInt(K_ENGINE_FAILURES, 0).coerceAtLeast(0)
    fun engineUpdateStatus(ctx: Context): String = sp(ctx).getString(K_ENGINE_UPDATE_STATUS, "").orEmpty()

    fun recordEngineUpdateSuccess(ctx: Context, atMs: Long, status: String) {
        sp(ctx).edit()
            .putLong(K_ENGINE_CHECK, atMs)
            .putInt(K_ENGINE_FAILURES, 0)
            .putLong(K_ENGINE_RETRY_AT, 0L)
            .putString(K_ENGINE_UPDATE_STATUS, status)
            .apply()
    }

    fun recordEngineUpdateFailure(ctx: Context, atMs: Long, status: String): Long {
        val failures = (engineUpdateFailures(ctx) + 1).coerceAtMost(31)
        val retryAt = EngineUpdatePolicy.retryAt(atMs, failures)
        sp(ctx).edit()
            .putInt(K_ENGINE_FAILURES, failures)
            .putLong(K_ENGINE_RETRY_AT, retryAt)
            .putString(K_ENGINE_UPDATE_STATUS, status.take(240))
            .apply()
        return retryAt
    }

    fun paletteKey(ctx: Context): String = sp(ctx).getString(K_PALETTE, Palettes.DEFAULT) ?: Palettes.DEFAULT
    fun setPaletteKey(ctx: Context, key: String) = sp(ctx).edit().putString(K_PALETTE, key).apply()
}
