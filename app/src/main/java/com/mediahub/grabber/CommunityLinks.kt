package com.mediahub.grabber

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

object CommunityLinks {
    const val TELEGRAM = "https://t.me/MediaGrabberN1"
    fun openTelegram(ctx: Context): Boolean = try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TELEGRAM)))
        true
    } catch (_: Exception) {
        Toast.makeText(ctx, R.string.telegram_no_handler, Toast.LENGTH_LONG).show()
        false
    }
}
