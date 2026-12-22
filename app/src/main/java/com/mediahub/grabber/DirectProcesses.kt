package com.mediahub.grabber

import java.util.concurrent.TimeUnit

/** Controls direct executables as well as silent conversions; never logs arguments. */
internal class DirectProcesses {
    /** Extra environment for bundled binaries (shared-library search path, TLS certificates). */
    var environment: Map<String, String> = emptyMap()

    private val active = mutableMapOf<String, Process>()
    private val stopped = mutableSetOf<String>()
    private var closed = false
    @Synchronized fun begin(id: String) { check(!closed); stopped.remove(id) }
    @Synchronized fun isStopped(id: String) = closed || id in stopped
    @Synchronized fun stop(id: String) { stopped.add(id); active[id]?.destroy() }
    @Synchronized fun finish(id: String) { active.remove(id); stopped.remove(id) }
    @Synchronized fun close() { closed = true; active.values.forEach { it.destroy() } }

    fun run(id: String, command: List<String>, keepRunning: () -> Boolean, onLine: (String) -> Unit = {}): Int {
        if (isStopped(id) || !keepRunning()) return -1
        val builder = ProcessBuilder(command).redirectErrorStream(true)
        if (environment.isNotEmpty()) builder.environment().putAll(environment)
        val proc = builder.start()
        synchronized(this) {
            check(active[id] == null) { "One direct process per job" }
            active[id] = proc
            if (closed || id in stopped) proc.destroy()
        }
        val reader = Thread({
            try {
                proc.inputStream.reader().use { input ->
                    val line = StringBuilder()
                    while (true) {
                        val c = input.read()
                        if (c < 0) break
                        if (c == 10 || c == 13) {
                            if (line.isNotEmpty()) runCatching { onLine(line.toString()) }
                            line.setLength(0)
                        } else if (line.length < 4096) line.append(c.toChar())
                    }
                    if (line.isNotEmpty()) runCatching { onLine(line.toString()) }
                }
            } catch (_: Exception) { /* stream closure during stop */ }
        }, "direct-output").apply { isDaemon = true; start() }
        try {
            while (!proc.waitFor(100, TimeUnit.MILLISECONDS)) {
                if (isStopped(id) || !keepRunning()) { proc.destroy(); break }
            }
            if (isStopped(id) || !keepRunning()) return -1
            return proc.exitValue()
        } finally {
            if (proc.isAlive) proc.destroy()
            if (!proc.waitFor(300, TimeUnit.MILLISECONDS)) proc.destroyForcibly()
            proc.waitFor(2, TimeUnit.SECONDS)
            if (!isStopped(id) && keepRunning()) reader.join(1_000)
            runCatching { proc.inputStream.close() }
            runCatching { proc.outputStream.close() }
            runCatching { proc.errorStream.close() }
            reader.join(500)
            synchronized(this) { if (active[id] === proc) active.remove(id) }
        }
    }
}
