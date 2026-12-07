package com.mediahub.grabber

import android.content.Context

object Selection {
    var url: String = ""
    var media: MediaInfo? = null
    var collectionMode: Boolean = false
    var refined: Boolean = false
    var playlistMode: Boolean = false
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

object Enqueuer {

    fun enqueue(
        ctx: Context, url: String, title: String, uploader: String, kind: Kind,
        row: FormatRow?, label: String, audioFormat: String? = null,
        playlist: Boolean = false, preset: Boolean = false, parallel: Int = 1,
        playlistIndex: Int = 0, clipRange: String = ""
    ): Job {
        JobQueue.load(ctx.applicationContext)
        val job = buildJob(url, title, uploader, kind, row, label, audioFormat,
            playlist, preset, parallel, playlistIndex, clipRange)
        JobQueue.add(job)
        DownloadService.start(ctx)
        return job
    }

    fun buildJob(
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
        playlistIndex: Int = 0,
        clipRange: String = ""
    ): Job {
        val outputAudioFormat = if (kind == Kind.AUDIO) audioFormat ?: row?.audioFormat else null
        val trimmedTitle = if (playlistIndex > 0 && !title.startsWith("$playlistIndex.")) {
            "%02d - %s".format(playlistIndex, title)
        } else {
            title
        }
        if (preset) {
            val sel = row?.formatId?.ifEmpty { null }
                ?: if (kind == Kind.AUDIO) "bestaudio/best"
                else "bestvideo+bestaudio/best"
            val plan = Native.buildPlan(
                kind = kind, formatId = "", height = row?.height ?: 0,
                progressive = false, playlist = playlist, audioFormat = outputAudioFormat,
                ffmpeg = Ytdlp.ffmpegReady, aria2 = Ytdlp.ariaReady,
                jsRuntime = "", parallel = parallel, selectorOverride = sel
            )
            val job = Job(
                url = url,
                title = trimmedTitle,
                uploader = uploader,
                thumbnail = null,
                kind = kind,
                qualityLabel = if (kind == Kind.AUDIO && outputAudioFormat == "mp3") "$label · MP3" else label,
                selector = sel,
                audioFormat = outputAudioFormat,
                extraArgs = plan.args,
                mergeOutput = plan.merge,
                playlist = playlist,
                parallelHint = parallel,
                playlistIndex = playlistIndex,
                clipRange = clipRange
            )
            return job
        }
        val plan = Native.buildPlan(
            kind = kind,
            formatId = row?.formatId ?: "",
            height = row?.height ?: 0,
            progressive = row?.progressive ?: false,
            playlist = playlist,
            audioFormat = outputAudioFormat,
            ffmpeg = Ytdlp.ffmpegReady,
            aria2 = Ytdlp.ariaReady,
            jsRuntime = "",
            parallel = parallel
        )
        val job = Job(
            parallelHint = parallel,
            playlistIndex = playlistIndex,
            url = url,
            title = trimmedTitle,
            uploader = uploader,
            thumbnail = null,
            kind = kind,
            qualityLabel = if (kind == Kind.AUDIO && outputAudioFormat == "mp3") "$label · MP3" else label,
            selector = plan.selector,
            audioFormat = outputAudioFormat,
            extraArgs = plan.args,
            mergeOutput = plan.merge,
            playlist = playlist,
            clipRange = clipRange
        )
        return job
    }
}
