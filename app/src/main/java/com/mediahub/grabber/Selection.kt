package com.mediahub.grabber

import android.content.Context
import android.content.Intent

/**
 * Hand-off between the link screen and the quality screen.
 * Same process, so a simple holder avoids stuffing a 100 KB JSON blob into an
 * Intent (which would hit the 1 MB Binder limit on big playlists).
 */
object Selection {
    var url: String = ""
    var media: MediaInfo? = null
    var collectionMode: Boolean = false

    /** Set once the exact quality list has been merged into the picking screen. */
    var refined: Boolean = false

    /** Set when the link is a playlist and its entries are being listed. */
    var playlistMode: Boolean = false

    /** Thumbnail work started before the screen opens (kills the blank header). */
    var thumbJob: kotlinx.coroutines.Deferred<android.graphics.Bitmap?>? = null

    fun clear() {
        url = ""
        media = null
        collectionMode = false
        refined = false
        playlistMode = false
        thumbJob?.cancel()
        thumbJob = null
    }
}

/** Builds a queued job from a chosen row and starts the download service. */
object Enqueuer {

    fun enqueue(
        ctx: Context,
        url: String,
        title: String,
        uploader: String,
        kind: Kind,
        row: FormatRow?,
        label: String,
        audioFormat: String? = null,
        playlist: Boolean = false,
        preset: Boolean = false,
        parallel: Int = 1,
        playlistIndex: Int = 0
    ): Job {
        JobQueue.load(ctx.applicationContext)
        // A preset row is already a complete selector: bypass format-id logic.
        if (preset) {
            val sel = row?.formatId?.ifEmpty { null }
                ?: if (kind == Kind.AUDIO) "bestaudio/best"
                else "bestvideo+bestaudio/best"
            val plan = Native.buildPlan(
                kind = kind, formatId = "", height = row?.height ?: 0,
                progressive = false, playlist = playlist, audioFormat = audioFormat,
                ffmpeg = Ytdlp.ffmpegReady, aria2 = Ytdlp.ariaReady,
                jsRuntime = "", parallel = parallel, selectorOverride = sel
            )
            val job = Job(
                url = url,
                title = title,
                uploader = uploader,
                thumbnail = null,
                kind = kind,
                qualityLabel = if (kind == Kind.AUDIO && audioFormat == "mp3") "$label · MP3" else label,
                selector = sel,
                audioFormat = audioFormat,
                extraArgs = plan.args,
                mergeOutput = plan.merge,
                playlist = playlist,
                parallelHint = parallel,
                playlistIndex = playlistIndex
            )
            JobQueue.add(job)
            DownloadService.start(ctx)
            return job
        }
        val plan = Native.buildPlan(
            kind = kind,
            formatId = row?.formatId ?: "",
            height = row?.height ?: 0,
            progressive = row?.progressive ?: false,
            playlist = playlist,
            audioFormat = audioFormat,
            ffmpeg = Ytdlp.ffmpegReady,
            aria2 = Ytdlp.ariaReady,
            jsRuntime = ""
        )
        val job = Job(
            parallelHint = parallel,
            playlistIndex = playlistIndex,
            url = url,
            title = title,
            uploader = uploader,
            thumbnail = row?.let { null },
            kind = kind,
            qualityLabel = if (kind == Kind.AUDIO && audioFormat == "mp3") "$label · MP3" else label,
            selector = plan.selector,
            audioFormat = audioFormat,
            extraArgs = plan.args,
            mergeOutput = plan.merge,
            playlist = playlist
        )
        JobQueue.add(job)
        DownloadService.start(ctx)
        return job
    }
}
