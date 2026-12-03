package com.mediahub.grabber

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/**
 * Watches the clipboard while the app is in the foreground and, when a video
 * link appears, posts a single "Download this?" notification.
 *
 * This is the single biggest speed feature in the app: the usual flow is
 * YouTube → Share/Copy link → Grabber → paste → wait. Now it is
 * copy → tap the notification → Download.
 *
 * Privacy: only the shape of the link is read, nothing is stored, and the
 * watcher stops with the app process. It can be turned off in Settings.
 */
object ClipWatch {

    private const val CHANNEL = "clip_links"
    private const val NOTIF_ID = 78

    private val HOSTS = listOf(
        "youtube.com", "youtu.be", "tiktok.com", "instagram.com", "facebook.com",
        "fb.watch", "x.com", "twitter.com", "vimeo.com", "reddit.com",
        "soundcloud.com", "dailymotion.com", "twitch.tv"
    )

    private var seen: String = ""
    private var started = false
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null

    fun start(ctx: Context) {
        if (started || !Prefs.watchClipboard(ctx)) return
        val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return
        started = true
        val l = ClipboardManager.OnPrimaryClipChangedListener {
            val text = runCatching {
                cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
            }.getOrNull().orEmpty()
            handle(ctx, text)
        }
        listener = l
        runCatching { cm.addPrimaryClipChangedListener(l) }
    }

    fun stop(ctx: Context) {
        val l = listener
        started = false
        if (l == null) return
        runCatching { ctx.getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(l) }
        listener = null
        started = false
    }

    private fun handle(ctx: Context, text: String) {
        if (!Prefs.watchClipboard(ctx)) return
        val url = Regex("https?://\\S+").find(text)?.value?.trimEnd('.', ',', ')') ?: return
        if (!isSupported(url) || url == seen) return
        seen = url
        notify(ctx, url)
    }

    private fun isSupported(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        return HOSTS.any { host == it || host.endsWith(".$it") }
    }

    private fun notify(ctx: Context, url: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Copied links", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "Offers to download a link you just copied" }
            )
        }
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, AskActivity::class.java)
                .putExtra(AskActivity.EXTRA_URL, url)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("Download this link?")
            .setContentText(url.substringAfter("://").take(60))
            .setStyle(NotificationCompat.BigTextStyle().bigText(url))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { nm.notify(NOTIF_ID, n) }
    }

    fun dismiss(ctx: Context) =
        runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }
}
