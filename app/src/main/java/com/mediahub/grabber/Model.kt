package com.mediahub.grabber

import java.util.UUID

enum class Kind { VIDEO, AUDIO, IMAGE }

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
    val score: Long,
    val audioFormat: String? = null,
    val photoCount: Int = 0,
    val estimated: Boolean = false
) : java.io.Serializable

enum class JobStatus { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELED }

data class Job(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnail: String?,
    val kind: Kind,
    val qualityLabel: String,
    val selector: String,
    val audioFormat: String? = null,
    val extraArgs: List<Pair<String, String>> = emptyList(),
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
    val parallelHint: Int = 1,
    val playlistIndex: Int = 0,
    val warning: String? = null,
    val clipRange: String = "",
    val savePending: Boolean = false,
    val pendingOutputs: List<String> = emptyList()
) {
    val isFinished get() = status == JobStatus.DONE || status == JobStatus.FAILED || status == JobStatus.CANCELED
}

fun human(n: Long): String {
    if (n <= 0) return "~"
    var v = n.toDouble()
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0) "${v.toInt()} ${units[i]}" else String.format("%.1f %s", v, units[i])
}
