package com.mediahub.grabber

import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.mediahub.grabber.domain.intake.MediaLinkRequest

/**
 * Immutable handoff from link intake/preview to a picker destination.
 * It travels with the Intent and is also saved with the Activity state, so a
 * picker never depends on whichever Activity most recently wrote process-wide
 * mutable selection fields.
 */
data class MediaRequest(
    val link: MediaLinkRequest,
    val media: MediaInfo,
    val refined: Boolean = false
) : java.io.Serializable {
    val url: String get() = link.url
    val collectionMode: Boolean
        get() = link.isCollection || (media.isCollection && !link.isVideoPage)
    val playlistMode: Boolean get() = link.isPlaylist
}

/** Typed, API-compatible access to the in-app Activity handoff and saved state. */
object MediaRequestTransfer {
    const val EXTRA_REQUEST = "com.mediahub.grabber.extra.MEDIA_REQUEST"

    fun attach(intent: Intent, request: MediaRequest): Intent = intent.putExtra(EXTRA_REQUEST, request)

    @Suppress("DEPRECATION")
    fun read(intent: Intent?): MediaRequest? {
        if (intent == null) return null
        return runCatching {
            intent.setExtrasClassLoader(MediaRequest::class.java.classLoader)
            if (Build.VERSION.SDK_INT >= 33) {
                intent.getSerializableExtra(EXTRA_REQUEST, MediaRequest::class.java)
            } else {
                intent.getSerializableExtra(EXTRA_REQUEST) as? MediaRequest
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    fun read(state: Bundle?): MediaRequest? {
        if (state == null) return null
        return runCatching {
            state.classLoader = MediaRequest::class.java.classLoader
            if (Build.VERSION.SDK_INT >= 33) {
                state.getSerializable(EXTRA_REQUEST, MediaRequest::class.java)
            } else {
                state.getSerializable(EXTRA_REQUEST) as? MediaRequest
            }
        }.getOrNull()
    }

    fun save(state: Bundle, request: MediaRequest) {
        state.putSerializable(EXTRA_REQUEST, request)
    }
}
