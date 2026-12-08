package com.mediahub.grabber

import java.io.File

/** Isolates retry cleanup and output discovery by queue job. */
object JobFiles {
    fun publishable(root: File, file: File, kind: Kind? = null): Boolean = file.isFile &&
        (if (kind == Kind.IMAGE) file.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "heic", "heif") else
        file.extension.lowercase() in setOf("mp4", "m4a", "mp3", "webm", "mkv", "mka", "ogg", "opus", "flac", "wav", "aac", "mov", "m4v", "3gp", "ts")) &&
        file.relativeTo(root).invariantSeparatorsPath.split('/').none { it.startsWith(".") } &&
        listOf(".part", ".ytdl", ".aria2", ".done", ".tmp").none { file.name.endsWith(it) }

    fun directory(root: File, id: String): File {
        require(id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) { "Invalid job ID" }
        return File(File(root, "jobs"), id)
    }
}
