package com.mediahub.grabber

import android.app.Application

/**
 * Starts the engine warm-up the moment the process is created, instead of when
 * the user first taps "Get formats".
 */
class GrabberApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Ytdlp.warmUpAsync(this)
    }
}
