package com.mediahub.grabber

import java.util.UUID

enum class Kind { VIDEO, AUDIO }

/**
 * `true` when the row came from the offline preset list and its [formatId] is a
 * yt-dlp *selector expression* ("bv*+ba/b") rather than a real format id ("137").
 * The download planner must pass those straight through — the id-based path
 * would produce the invalid "-f bv*+ba/b+bestaudio".
 */
val FormatRow.isPreset get() = formatId.contains('*') || formatId.contains('/') || formatId == "b"

data class FormatRow(
    val kind: Kind,
    val formatId: String,
    val label: String,
    val sub: String,
    val size: Long,
    val height: Int,
    val fps: Int,
    val progressive: Boolean,
    val score: Long
)

enum class JobStatus { QUEUED, RUNNING, DONE, FAILED, CANCELED }

/** One download request, from queue to result. */
data class Job(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnail: String?,
    val kind: Kind,
    val qualityLabel: String,
    val selector: String,
    val audioFormat: String? = null,      // "mp3" or null = original
    val extraArgs: List<Pair<String, String>> = emptyList(), // decided by the Rust core
    val mergeOutput: Boolean = false,
    val playlist: Boolean = false,
    val status: JobStatus = JobStatus.QUEUED,
    val progress: Float = 0f,
    val eta: String = "",
    val speed: String = "",
    val filePath: String? = null,
    val mediaUri: String? = null,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long = 0L,
    val bytes: Long = 0L,
    val displayName: String = "",
    val favorite: Boolean = false,
    /** How many jobs run together in this batch (1..10) — splits the bandwidth. */
    val parallelHint: Int = 1,
    /** 1-based position inside a playlist, shown in the row. */
    val playlistIndex: Int = 0
) {
    val isFinished get() = status == JobStatus.DONE || status == JobStatus.FAILED || status == JobStatus.CANCELED
}

/** Formats a byte count the way grab.py's human() does. */
fun human(n: Long): String {
    if (n <= 0) return "~"
    var v = n.toDouble()
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0) "${v.toInt()} ${units[i]}" else String.format("%.1f %s", v, units[i])
}
