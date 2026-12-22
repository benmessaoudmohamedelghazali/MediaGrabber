package com.mediahub.grabber

/**
 * Pure bounded ring of diagnostic lines that always keeps the newest [capacity] lines.
 * Kept free of Android types so capacity and eviction behavior are unit-testable on the JVM.
 */
class LineRing(private val capacity: Int = MAX_LOG_LINES) {
    private val data = ArrayDeque<String>()

    val size: Int
        @Synchronized get() = data.size

    @Synchronized
    fun add(line: String) {
        data.addLast(line)
        while (data.size > capacity) data.removeFirst()
    }

    @Synchronized
    fun addAll(lines: Collection<String>) {
        for (line in lines) data.addLast(line)
        while (data.size > capacity) data.removeFirst()
    }

    @Synchronized
    fun clear() {
        data.clear()
    }

    @Synchronized
    fun snapshot(): List<String> = data.toList()

    companion object {
        const val MAX_LOG_LINES: Int = 10_000
    }
}
