package com.mediahub.grabber

import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** A job-local and short-lived host recovery policy. */
object DownloadRecovery {
    private val ariaExit = Regex("aria2c?\\s+exited\\s+with\\s+code\\s+(\\d+)\\b", RegexOption.IGNORE_CASE)
    private val builtinHosts = ConcurrentHashMap<String, Long>()
    private const val HOST_TTL_MS = 30L * 60 * 1000

    fun ariaExitCode(message: String?): Int? =
        message?.let { ariaExit.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    fun shouldUseBuiltin(usedAria2: Boolean, exitCode: Int?): Boolean =
        usedAria2 && exitCode in setOf(1, 2, 5, 6, 7, 8, 19, 22, 23, 24, 29)

    fun hostOf(url: String): String =
        runCatching { URI(url).host.orEmpty().lowercase() }.getOrDefault("")

    fun rememberBuiltinHost(url: String) {
        if (ExtractionPolicy.isYouTubeUrl(url)) return
        val h = hostOf(url)
        if (h.isNotEmpty()) builtinHosts[h] = System.currentTimeMillis()
    }

    fun prefersBuiltinHost(url: String): Boolean {
        if (ExtractionPolicy.isYouTubeUrl(url)) return false
        val h = hostOf(url)
        if (h.isEmpty()) return false
        val at = builtinHosts[h] ?: return false
        if (System.currentTimeMillis() - at > HOST_TTL_MS) {
            builtinHosts.remove(h)
            return false
        }
        return true
    }

    fun builtinArgs(args: List<Pair<String, String>>, fragments: Int): List<Pair<String, String>> =
        args.filterNot { it.first in setOf("--downloader", "--downloader-args", "--max-downloads", "-N", "--concurrent-fragments") } +
            listOf("--downloader" to "native", "-N" to fragments.coerceIn(1, 32).toString(),
                "--concurrent-fragments" to fragments.coerceIn(1, 32).toString())
}
