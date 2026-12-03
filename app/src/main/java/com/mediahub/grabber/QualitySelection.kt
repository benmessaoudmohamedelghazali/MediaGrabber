package com.mediahub.grabber

/** Stable format identity first, semantic preset match second; never silently pick row zero. */
object QualitySelection {
    fun restore(previous: FormatRow?, incoming: List<FormatRow>): Pair<List<FormatRow>, Int> {
        if (previous == null || incoming.firstOrNull()?.kind?.let { it != previous.kind } == true) {
            return incoming to 0
        }
        val exact = incoming.indexOfFirst {
            it.kind == previous.kind && it.formatId == previous.formatId && it.audioFormat == previous.audioFormat
        }
        if (exact >= 0) return incoming to exact
        // Height/fps are stable even when translated/decorated labels change.
        val semantic = if (previous.isPreset && previous.height > 0) incoming.indexOfFirst {
            it.kind == previous.kind && it.height == previous.height &&
                (previous.fps == 0 || previous.fps == it.fps) && it.audioFormat == previous.audioFormat
        } else -1
        if (semantic >= 0) return incoming to semantic
        // Keep the selected selector usable if the extractor cannot supply an equivalent.
        // This also preserves MP3 and Best/Single-file presets across exact-list replacement.
        return (listOf(previous) + incoming) to 0
    }
}
