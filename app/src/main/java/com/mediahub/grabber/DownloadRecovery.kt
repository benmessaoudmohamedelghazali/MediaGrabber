package com.mediahub.grabber

/** A job-local recovery policy, not a permanent change to the user's engine preference. */
object DownloadRecovery {
    private val ariaExit = Regex("aria2c?\\s+exited\\s+with\\s+code\\s+(\\d+)\\b", RegexOption.IGNORE_CASE)
    fun ariaExitCode(message: String?): Int? =
        message?.let { ariaExit.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    // Network/remote/resume failures can benefit from a different HTTP stack.
    // Do not mask local disk/permission/integrity failures by switching engines.
    fun shouldUseBuiltin(usedAria2: Boolean, exitCode: Int?): Boolean =
        usedAria2 && exitCode in setOf(1, 2, 5, 6, 7, 8, 19, 22, 23, 24, 29)

    fun builtinArgs(args: List<Pair<String, String>>, fragments: Int): List<Pair<String, String>> =
        args.filterNot { it.first in setOf("--downloader", "--downloader-args", "--max-downloads", "-N", "--concurrent-fragments") } +
            listOf("--downloader" to "native", "-N" to fragments.coerceIn(1, 32).toString(),
                "--concurrent-fragments" to fragments.coerceIn(1, 32).toString())
}
