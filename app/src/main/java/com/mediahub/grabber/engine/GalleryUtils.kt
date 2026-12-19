package com.mediahub.grabber.engine

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.mediahub.grabber.Diag
import com.mediahub.grabber.SavedMedia

/**
 * PR 6: Utilities for gallery integration and media discovery.
 *
 * Provides helpers for querying the system MediaStore, validating URIs,
 * and ensuring published files are accessible from the system gallery.
 */
object GalleryUtils {

    /**
     * Verifies that a content URI is still accessible in MediaStore.
     * Returns false if the file was deleted externally.
     */
    fun isUriAccessible(context: Context, uri: Uri): Boolean {
        return runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use {
                it.count > 0
            } ?: false
        }.getOrDefault(false)
    }

    /**
     * Returns the display name for a content URI from MediaStore.
     */
    fun getDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)
                } else null
            }
        }.getOrNull()
    }

    /**
     * Returns the MIME type for a content URI.
     */
    fun getMimeType(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.getType(uri)
        }.getOrNull()
    }

    /**
     * Returns the file size for a content URI.
     */
    fun getFileSize(context: Context, uri: Uri): Long {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getLong(0)
                } else 0L
            } ?: 0L
        }.getOrDefault(0L)
    }

    /**
     * Validates a list of SavedMedia entries and removes any whose URIs
     * are no longer accessible (files deleted from system gallery).
     */
    fun pruneInvalidEntries(context: Context, items: List<SavedMedia>): List<SavedMedia> {
        val valid = items.filter { media ->
            runCatching {
                val uri = Uri.parse(media.uri)
                isUriAccessible(context, uri)
            }.getOrDefault(false)
        }
        
        val pruned = items.size - valid.size
        if (pruned > 0) {
            Diag.add("gallery", "Pruned $pruned invalid catalog entries")
        }
        
        return valid
    }

    /**
     * Returns a human-readable label for a MIME type.
     */
    fun mimeLabel(mime: String): String = when {
        mime.startsWith("video/") -> "Video"
        mime.startsWith("audio/") -> "Audio"
        mime.startsWith("image/") -> "Image"
        else -> "File"
    }

    /**
     * Returns the appropriate icon resource name for a MIME type.
     */
    fun mimeIcon(mime: String): String = when {
        mime.startsWith("video/") -> "ic_video"
        mime.startsWith("audio/") -> "ic_audio"
        mime.startsWith("image/") -> "ic_image"
        else -> "ic_file"
    }
}
