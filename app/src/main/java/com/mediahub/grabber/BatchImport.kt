package com.mediahub.grabber

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Bounded input and pure preview/mode rules for local playlist documents. */
object BatchImport {
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_ITEMS = 1000

    data class Entry(val url: String, val title: String, val group: String, val sourceIndex: Int)
    data class Preview(val format: String, val entries: List<Entry>, val duplicates: Int,
                       val skipped: Int, val reasons: List<String>)
    enum class Mode { BEST_VIDEO, VIDEO_1080, VIDEO_720, ORIGINAL_AUDIO, MP3 }

    /** Does not take ownership of the stream; caller closes the Android content stream. */
    fun readText(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(bytes.size().toLong() + n <= MAX_BYTES) { "Playlist is too large (maximum 2 MiB)" }
            bytes.write(buffer, 0, n)
        }
        val raw = bytes.toByteArray()
        val (charset, offset) = when {
            raw.size >= 2 && raw[0] == 0xff.toByte() && raw[1] == 0xfe.toByte() -> Charsets.UTF_16LE to 2
            raw.size >= 2 && raw[0] == 0xfe.toByte() && raw[1] == 0xff.toByte() -> Charsets.UTF_16BE to 2
            else -> Charsets.UTF_8 to 0
        }
        return try {
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw, offset, raw.size - offset)).toString().removePrefix("\uFEFF")
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException("Save the playlist as UTF-8 or UTF-16 with a BOM", e)
        }
    }

    fun preview(json: String): Preview {
        val root = JSONObject(json)
        require(!root.has("error")) { root.optString("error", "Could not parse this playlist") }
        val entries = root.optJSONArray("entries")
        val count = entries?.length() ?: 0
        require(count <= MAX_ITEMS) { "Playlist has $count links; split it into files with at most $MAX_ITEMS links" }
        val skipped = root.optJSONArray("skipped_items")
        return Preview(root.optString("format", "playlist"), (0 until count).map { index ->
            val entry = entries!!.getJSONObject(index)
            val url = entry.getString("url")
            // JNI validates too. Keep this trust boundary explicit before constructing download jobs.
            val uri = java.net.URI(url)
            require(uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.rawUserInfo == null) {
                "Playlist contains an unsafe or invalid URL"
            }
            val host = uri.host.orEmpty()
            Entry(url, entry.optString("title").ifBlank { "Media ${index + 1} · $host" },
                entry.optString("group").takeUnless { entry.isNull("group") }.orEmpty(), index + 1)
        }, root.optInt("duplicate_count", 0), skipped?.length() ?: 0,
            (0 until minOf(skipped?.length() ?: 0, 3)).map {
                skipped!!.optJSONObject(it)?.optString("reason").orEmpty()
            }.filter { it.isNotBlank() }.distinct())
    }

    fun row(mode: Mode): FormatRow = when (mode) {
        Mode.BEST_VIDEO -> FormatRow(Kind.VIDEO, "bv*+ba/b", "Best video", "", 0, 0, 0, false, 100)
        Mode.VIDEO_1080 -> FormatRow(Kind.VIDEO, "bv*[height<=1080]+ba/b[height<=1080]", "Up to 1080p", "", 0, 1080, 0, false, 90)
        Mode.VIDEO_720 -> FormatRow(Kind.VIDEO, "bv*[height<=720]+ba/b[height<=720]", "Up to 720p", "", 0, 720, 0, false, 80)
        Mode.ORIGINAL_AUDIO -> FormatRow(Kind.AUDIO, "ba/b", "Original audio", "", 0, 0, 0, false, 100)
        Mode.MP3 -> FormatRow(Kind.AUDIO, "ba/b", "MP3", "", 0, 0, 0, false, 90, audioFormat = "mp3")
    }

    fun selected(preview: Preview, flags: BooleanArray): List<Entry> {
        require(flags.size == preview.entries.size) { "Selection does not match this playlist" }
        return preview.entries.filterIndexed { index, _ -> flags[index] }
    }
}
