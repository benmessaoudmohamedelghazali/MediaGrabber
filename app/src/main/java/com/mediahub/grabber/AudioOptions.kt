package com.mediahub.grabber

/** Conversion is an output choice, not a source stream: keep it after exact formats replace presets. */
internal object AudioOptions {
    fun rows(source: List<FormatRow>): List<FormatRow> = if (source.any { it.audioFormat == "mp3" }) source else
        source + FormatRow(Kind.AUDIO, "ba/b", "MP3", "converted after download", 0, 0, 0, false, 0, audioFormat = "mp3")
}
