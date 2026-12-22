package com.mediahub.grabber

import android.app.Application

/**
 * Starts the engine warm-up the moment the process is created, instead of when
 * the user first taps "Get formats".
 */
class GrabberApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppTheme.apply(this)
        AppColors.init(this)
        Diag.attach(this)
        // A previous process can die mid-download: remove private, stale URL handoff files.
        java.io.File(cacheDir, "extraction-handoff").deleteRecursively()
        Ytdlp.warmUpAsync(this)
    }
}
