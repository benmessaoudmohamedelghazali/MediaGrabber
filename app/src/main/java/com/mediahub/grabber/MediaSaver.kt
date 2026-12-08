package com.mediahub.grabber

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File

/**
 * Copies a finished file out of the app sandbox into the shared media store,
 * so it shows up in Gallery / Music / Files exactly like a normal download.
 */
object MediaSaver {

    fun publish(ctx: Context, src: File, kind: Kind): Uri? {
        if (!src.exists() || src.length() == 0L) return null
        val resolver = ctx.contentResolver
        val mime = guessMime(src, kind) ?: "application/octet-stream"
        val isAudio = mime.startsWith("audio/")
        val isImage = mime.startsWith("image/")
        val collection = if (isImage) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else if (isAudio)
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        val relative = if (isImage) Environment.DIRECTORY_PICTURES + "/MediaGrabber" else if (isAudio) Environment.DIRECTORY_MUSIC + "/MediaGrabber"
        else Environment.DIRECTORY_MOVIES + "/MediaGrabber"

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, src.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        runCatching {
            val stream = resolver.openOutputStream(uri) ?: error("Unable to open media destination")
            stream.use { out -> src.inputStream().use { it.copyTo(out, 128 * 1024) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) > 0) { "Unable to publish media" }
            return uri
        }
        runCatching { resolver.delete(uri, null, null) }
        return null
    }

    fun guessMime(f: File, kind: Kind? = null): String? {
        val ext = f.extension.lowercase()
        if (ext == "webm" && kind == Kind.AUDIO) return "audio/webm"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: when (ext) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "avif" -> "image/avif"
                "heic", "heif" -> "image/heif"
                "m4a" -> "audio/mp4"
                "opus", "ogg" -> "audio/ogg"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "mp3" -> "audio/mpeg"
                "mp4" -> "video/mp4"
                else -> null
            }
    }

    fun openIntent(ctx: Context, uriString: String?): android.content.Intent? {
        val s = uriString ?: return null
        val uri = Uri.parse(s)
        val resolver = ctx.contentResolver
        // CRITICAL: must run BEFORE the Intent is built – Intent mutates its own
        // mimeType field after construction, so a lazy read would return video/*
        // for everything (and MP3s would not open).
        val mime = runCatching { resolver.getType(uri) }.getOrNull()
            ?: if (uriString.contains("audio")) "audio/*" else if (uriString.contains("images")) "image/*" else "video/*"
        return android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
