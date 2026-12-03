package com.mediahub.grabber

import android.content.Context

/** Release stub: the developer test runner exists only in src/debug. */
object DeveloperDiagnostics {
    fun run(@Suppress("UNUSED_PARAMETER") ctx: Context): String =
        error("Developer self-checks are available only in debug builds")
}
