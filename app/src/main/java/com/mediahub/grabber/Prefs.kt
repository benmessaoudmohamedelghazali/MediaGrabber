package com.mediahub.grabber

import android.content.Context
import android.content.SharedPreferences
import androidx.documentfile.provider.DocumentFile

/**
 * User-visible download destination.
 *
 * Default is the Gallery (Movies/MediaGrabber, Music/MediaGrabber) — no
 * permission needed. If the user picks a folder (SD card, USB, another app's
 * folder) we keep the tree URI and write there instead, because "my downloads
 * went somewhere I cannot find" is the single most common complaint about
 * downloaders.
 */
object Prefs {

    private const val FILE = "grabber_prefs"
    private const val K_TREE = "download_tree"       // folder for both kinds
    private const val K_FOLDER_LABEL = "download_label"
    private const val K_ASK_LINK = "ask_on_link"     // confirm before starting
    private const val K_WATCH_CLIP = "watch_clip"    // offer copied links
    private const val K_HISTORY = "keep_history"     // keep finished jobs
    private const val K_MP3_DEFAULT = "mp3_default"  // audio tab starts as MP3
    private const val K_PARALLEL = "parallel_downloads"
    private const val K_LIMIT_KBPS = "limit_kbps"
    private const val K_AVOID_THROTTLE = "avoid_throttle"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun treeUri(ctx: Context): String = sp(ctx).getString(K_TREE, "") ?: ""

    fun setTree(ctx: Context, uri: String?, label: String) {
        sp(ctx).edit().putString(K_TREE, uri ?: "").putString(K_FOLDER_LABEL, label).apply()
    }

    /** Human label for the current destination: "Gallery" or the folder name. */
    fun destinationLabel(ctx: Context): String {
        val uri = treeUri(ctx)
        if (uri.isEmpty()) return "Gallery › MediaGrabber"
        val label = sp(ctx).getString(K_FOLDER_LABEL, "") ?: ""
        if (label.isNotEmpty()) return label
        return DocumentFile.fromTreeUri(ctx, android.net.Uri.parse(uri))?.name ?: "Chosen folder"
    }

    fun watchClipboard(ctx: Context): Boolean = sp(ctx).getBoolean(K_WATCH_CLIP, true)
    fun setWatchClipboard(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(K_WATCH_CLIP, on).apply()

    fun keepHistory(ctx: Context): Boolean = sp(ctx).getBoolean(K_HISTORY, true)
    fun setKeepHistory(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(K_HISTORY, on).apply()

    fun mp3Default(ctx: Context): Boolean = sp(ctx).getBoolean(K_MP3_DEFAULT, false)
    fun setMp3Default(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(K_MP3_DEFAULT, on).apply()

    /** How many downloads may run at once (1..10). Default 3: faster than one,
     *  but does not starve a phone CPU or a mobile link. */
    /** Bounds for the batch size; the UI builds one chip per value. */
    val LIMITS = 1..10

    fun clampParallel(n: Int): Int = n.coerceIn(LIMITS)

    fun parallelDownloads(ctx: Context): Int = clampParallel(sp(ctx).getInt(K_PARALLEL, 3))
    fun setParallelDownloads(ctx: Context, n: Int) =
        sp(ctx).edit().putInt(K_PARALLEL, clampParallel(n)).apply()

    /** Optional speed cap in KB/s (0 = unlimited). For people on metered data. */
    fun speedLimitKBps(ctx: Context): Int = sp(ctx).getInt(K_LIMIT_KBPS, 0).coerceIn(0, 100_000)
    fun speedLimitBps(ctx: Context): Long = speedLimitKBps(ctx).toLong() * 1024L
    fun setSpeedLimitKBps(ctx: Context, kbps: Int) =
        sp(ctx).edit().putInt(K_LIMIT_KBPS, kbps.coerceIn(0, 100_000)).apply()

    /** Retry throttle-locked YouTube formats instead of downloading them slowly. */
    fun avoidThrottling(ctx: Context): Boolean = sp(ctx).getBoolean(K_AVOID_THROTTLE, true)
    fun setAvoidThrottling(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(K_AVOID_THROTTLE, on).apply()

    fun askOnLink(ctx: Context): Boolean = sp(ctx).getBoolean(K_ASK_LINK, false)
    fun setAskOnLink(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_ASK_LINK, on).apply()
}
