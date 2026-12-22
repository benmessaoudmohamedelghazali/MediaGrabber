package com.mediahub.grabber

/** Transfer failures must not turn an optional artwork failure or a pause into a redownload. */
internal object AttemptPolicy {
    fun stopped(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any {
        it is java.util.concurrent.CancellationException ||
            it.javaClass.simpleName.contains("Canceled", true) || it.javaClass.simpleName.contains("Cancelled", true)
    }

    /**
     * Engine/budget kill (e.g. YoutubeDL.CanceledException from destroyProcessById) or TimeoutException.
     * Callers must still check `request.cancelled` and coroutine Job active-ness before treating it as non-fatal.
     */
    fun engineTimeoutOrKill(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any {
        it is java.util.concurrent.TimeoutException ||
            it.javaClass.simpleName.contains("Canceled", true) || it.javaClass.simpleName.contains("Cancelled", true)
    }
    fun postProcessing(message: String): Boolean =
        message.contains("Postprocessing:", true) || message.contains("Postprocessor", true) ||
            message.contains("thumbnail embedding", true) || message.contains("Conversion failed", true)

    /** Detect a selector failure separately from a transport/engine failure. */
    fun formatUnavailable(message: String): Boolean {
        val normalized = message.lowercase(java.util.Locale.ROOT)
        return normalized.contains("requested format is not available") ||
            normalized.contains("requested format not available") ||
            normalized.contains("requested format is unavailable")
    }
    fun retry(usedAria: Boolean, exit: Int?, message: String, stopped: Boolean): Boolean =
        !stopped && !postProcessing(message) && usedAria &&
            (DownloadRecovery.shouldUseBuiltin(true, exit) || exit == null)

    fun outputArgs(kind: Kind, audioFormat: String?): List<Pair<String, String>> =
        if (kind == Kind.AUDIO && audioFormat.equals("mp3", true))
            listOf("-x" to "", "--audio-format" to "mp3", "--audio-quality" to "0") else emptyList()

    fun artworkArgs(media: java.io.File, image: java.io.File, output: java.io.File): List<String>? = when (media.extension.lowercase()) {
        "mp3", "m4a", "mp4", "m4v", "mov" -> listOf(
            "-y", "-nostdin", "-i", media.absolutePath, "-i", image.absolutePath,
            "-map", if (media.extension.lowercase() in setOf("mp3", "m4a")) "0:a:0" else "0", "-map", "1:v:0", "-map_metadata", "0", "-c", "copy",
            "-c:v:${if (media.extension.lowercase() in setOf("mp3", "m4a")) 0 else 1}", "mjpeg",
            "-disposition:v:${if (media.extension.lowercase() in setOf("mp3", "m4a")) 0 else 1}", "attached_pic",
            output.absolutePath
        )
        else -> null
    }
}

/** Polls stop state even before a blocking engine has registered its process, or while it is silent. */
internal object EngineProcessGuard {
    fun <T> run(id: String, active: () -> Boolean, destroy: (String) -> Unit, block: () -> T): T {
        if (!active()) throw java.util.concurrent.CancellationException("Job paused or stopped")
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val watcher = Thread({
            while (!done.get()) {
                if (!active()) runCatching { destroy(id) }
                try { Thread.sleep(75) } catch (_: InterruptedException) { break }
            }
        }, "engine-stop-guard").apply { isDaemon = true; start() }
        try { return block() } finally {
            done.set(true); watcher.interrupt(); watcher.join(500)
            runCatching { destroy(id) }
        }
    }
}
