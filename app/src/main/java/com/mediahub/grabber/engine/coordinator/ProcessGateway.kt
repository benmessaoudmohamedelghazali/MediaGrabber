package com.mediahub.grabber.engine.coordinator

import com.yausername.youtubedl_android.YoutubeDL
import java.util.concurrent.ConcurrentHashMap

/**
 * Gateway for external OS processes (yt-dlp, aria2, ffmpeg).
 *
 * Tracks every launched process by a stable [jobId] and provides
 * atomic start/stop/cancel semantics. This replaces the ad-hoc
 * `activeProcessIds` map and scattered `directProcesses.stop()` calls
 * that previously lived inside DownloadService.
 *
 * Thread-safe: backed by [ConcurrentHashMap].
 */
class ProcessGateway {

    /** External processes keyed by jobId → YT-DLP process id. */
    private val active = ConcurrentHashMap<String, ProcessHandle>()

    data class ProcessHandle(
        val ytdlpProcessId: String,
        val kind: ProcessKind,
        val startedAt: Long = System.currentTimeMillis()
    )

    enum class ProcessKind { YTDLP, ARIA2, FFMPEG, BUILTIN }

    /** Register a process. Replaces any existing handle for the same [jobId]. */
    fun register(jobId: String, ytdlpProcessId: String, kind: ProcessKind) {
        active[jobId] = ProcessHandle(ytdlpProcessId, kind)
    }

    /** Kill and remove the process for [jobId]. Returns true if a process was actually stopped. */
    fun stop(jobId: String): Boolean {
        val handle = active.remove(jobId) ?: return false
        runCatching { YoutubeDL.getInstance().destroyProcessById(handle.ytdlpProcessId) }
        return true
    }

    /** Stop all tracked processes. Used on service shutdown. */
    fun stopAll() {
        val ids = active.keys.toList()
        ids.forEach { stop(it) }
    }

    /** Whether a process is currently tracked for [jobId]. */
    fun isRunning(jobId: String): Boolean = active.containsKey(jobId)

    /** Number of active processes. */
    fun activeCount(): Int = active.size

    /** Snapshot of all active handles (for diagnostics). */
    fun snapshot(): Map<String, ProcessHandle> = active.toMap()
}
