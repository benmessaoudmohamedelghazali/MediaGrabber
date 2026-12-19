package com.mediahub.grabber.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.mediahub.grabber.Job
import com.mediahub.grabber.JobStatus
import com.mediahub.grabber.Kind
import org.json.JSONArray

/**
 * Room entity representing a download job persisted in the local database.
 * Mirrors the in-memory [Job] model but uses types native to SQLite.
 */
@Entity(tableName = "jobs")
data class JobEntity(
    @PrimaryKey
    val id: String,
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnail: String?,
    val kind: String,               // Kind.name
    val qualityLabel: String,
    val selector: String,
    val audioFormat: String?,
    val extraArgs: String,          // JSON-encoded List<Pair<String,String>>
    val mergeOutput: Boolean,
    val playlist: Boolean,
    val status: String,             // JobStatus.name
    val progress: Float,
    val eta: String,
    val speed: String,
    val filePath: String?,
    val mediaUri: String?,
    val error: String?,
    val createdAt: Long,
    val finishedAt: Long,
    val bytes: Long,
    val displayName: String,
    val favorite: Boolean,
    val parallelHint: Int,
    val playlistIndex: Int,
    val warning: String?,
    val clipRange: String,
    val savePending: Boolean,
    val pendingOutputs: String      // JSON-encoded List<String>
)

fun JobEntity.toJob(): Job = Job(
    id = id,
    url = url,
    title = title,
    uploader = uploader,
    thumbnail = thumbnail,
    kind = runCatching { Kind.valueOf(kind) }.getOrDefault(Kind.VIDEO),
    qualityLabel = qualityLabel,
    selector = selector,
    audioFormat = audioFormat,
    extraArgs = runCatching {
        val arr = JSONArray(extraArgs)
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONArray(i)?.let { p -> p.getString(0) to p.optString(1) }
        }
    }.getOrDefault(emptyList()),
    mergeOutput = mergeOutput,
    playlist = playlist,
    status = runCatching { JobStatus.valueOf(status) }.getOrDefault(JobStatus.QUEUED),
    progress = progress,
    eta = eta,
    speed = speed,
    filePath = filePath,
    mediaUri = mediaUri,
    error = error,
    createdAt = createdAt,
    finishedAt = finishedAt,
    bytes = bytes,
    displayName = displayName,
    favorite = favorite,
    parallelHint = parallelHint,
    playlistIndex = playlistIndex,
    warning = warning,
    clipRange = clipRange,
    savePending = savePending,
    pendingOutputs = runCatching {
        val arr = JSONArray(pendingOutputs)
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())
)

fun Job.toEntity(): JobEntity {
    val argsJson = JSONArray().apply {
        extraArgs.forEach { (k, v) -> put(JSONArray().put(k).put(v)) }
    }.toString()
    val pendingJson = JSONArray(pendingOutputs).toString()
    return JobEntity(
        id = id,
        url = url,
        title = title,
        uploader = uploader,
        thumbnail = thumbnail,
        kind = kind.name,
        qualityLabel = qualityLabel,
        selector = selector,
        audioFormat = audioFormat,
        extraArgs = argsJson,
        mergeOutput = mergeOutput,
        playlist = playlist,
        status = status.name,
        progress = progress,
        eta = eta,
        speed = speed,
        filePath = filePath,
        mediaUri = mediaUri,
        error = error,
        createdAt = createdAt,
        finishedAt = finishedAt,
        bytes = bytes,
        displayName = displayName,
        favorite = favorite,
        parallelHint = parallelHint,
        playlistIndex = playlistIndex,
        warning = warning,
        clipRange = clipRange,
        savePending = savePending,
        pendingOutputs = pendingJson
    )
}
