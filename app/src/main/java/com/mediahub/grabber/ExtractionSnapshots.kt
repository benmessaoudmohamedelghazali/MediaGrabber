package com.mediahub.grabber

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Short-lived, bounded RAM-only handoff. Never stored in history or the compact disk cache. */
class ExtractionSnapshotStore(private val now: () -> Long = System::currentTimeMillis) {
    private data class Entry(val created: Long, val engine: String, val json: String, val expires: Long)
    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized fun put(url: String, payload: String, engine: String, collection: Boolean = false): Boolean {
        val key = ExtractionPolicy.cacheKey(url)
        entries.remove(key)
        if (collection || engine.isBlank() || payload.length > MAX_BYTES || payload.toByteArray().size > MAX_BYTES) return false
        val prepared = runCatching { prepare(JSONObject(payload)) }.getOrNull() ?: return false
        val time = now()
        if (prepared.second <= time + EXPIRY_MARGIN_MS) return false
        entries[key] = Entry(time, engine, prepared.first.toString(), minOf(time + TTL_MS, prepared.second - EXPIRY_MARGIN_MS))
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
        return true
    }

    @Synchronized fun get(url: String, engine: String): String? {
        val key = ExtractionPolicy.cacheKey(url)
        val entry = entries[key] ?: return null
        if (now() < entry.created || now() >= entry.expires || engine != entry.engine) {
            entries.remove(key); return null
        }
        return entry.json
    }
    @Synchronized fun invalidate(url: String) { entries.remove(ExtractionPolicy.cacheKey(url)) }
    @Synchronized fun clear() { entries.clear() }

    private fun prepare(root: JSONObject): Pair<JSONObject, Long> {
        require(root.optString("_type", "video") == "video" && !root.has("entries"))
        require(!root.optBoolean("is_live") && root.optString("live_status") !in setOf("is_live", "is_upcoming", "post_live"))
        require(!root.optBoolean("has_drm"))
        val output = copy(root, META + FORMAT)
        output.put("_type", "video")
        var expires = Long.MAX_VALUE
        fun webUrl(raw: String) {
            val uri = URI(raw)
            require(uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.rawUserInfo == null)
            uri.rawQuery.orEmpty().split('&').filter { it.substringBefore('=') in setOf("expire", "expires") }.forEach {
                val seconds = it.substringAfter('=', "").toLongOrNull()
                if (seconds != null && seconds in 1..Long.MAX_VALUE / 1000) expires = minOf(expires, seconds * 1000)
            }
        }
        fun stream(input: JSONObject): JSONObject {
            require(!input.optBoolean("has_drm") && !input.has("hls_aes") && !input.has("cookies"))
            val protocol = input.optString("protocol").lowercase()
            require(protocol in setOf("", "http", "https", "m3u8", "m3u8_native", "http_dash_segments"))
            webUrl(input.getString("url"))
            val result = copy(input, FORMAT)
            for (name in listOf("manifest_url", "fragment_base_url")) {
                if (!input.isNull(name) && input.optString(name).isNotBlank()) webUrl(input.getString(name))
            }
            input.optJSONArray("fragments")?.let { fragments ->
                val safe = JSONArray()
                for (index in 0 until fragments.length()) {
                    val fragment = fragments.getJSONObject(index)
                    val f = copy(fragment, setOf("url", "path", "duration", "range", "fragment_count"))
                    if (!fragment.isNull("url")) webUrl(fragment.getString("url"))
                    if (!fragment.isNull("path")) {
                        val path = fragment.getString("path")
                        require(!path.startsWith("/") && !path.contains("\\") && !path.contains(":") && path.split('/').none { it == ".." })
                    }
                    safe.put(f)
                }
                result.put("fragments", safe)
            }
            // Only real HTTP headers; no cookies, local filenames or postprocessor directives.
            input.optJSONObject("http_headers")?.let { result.put("http_headers", headers(it)) }
            return result
        }
        for (key in listOf("thumbnail", "webpage_url", "original_url")) {
            if (!root.isNull(key) && root.optString(key).isNotBlank()) webUrl(root.getString(key))
        }
        root.optJSONObject("http_headers")?.let { output.put("http_headers", headers(it)) }
        val formats = root.optJSONArray("formats")
        require(formats != null && formats.length() > 0)
        val safeFormats = JSONArray()
        for (index in 0 until formats.length()) {
            val format = formats.getJSONObject(index)
            // Storyboards aren't downloadable audio/video selections. Do not discard usable media.
            if (format.optString("protocol") == "mhtml" && format.optString("vcodec") in setOf("none", "images") && format.optString("acodec") == "none") continue
            safeFormats.put(stream(format))
        }
        require(safeFormats.length() > 0)
        output.put("formats", safeFormats)
        // Selected download fields are deliberately absent: yt-dlp must reselect using the job's -f.
        for (key in listOf("url", "fragments", "manifest_url", "fragment_base_url", "http_headers")) {
            if (key != "http_headers") output.remove(key)
        }
        return output to expires
    }

    private fun headers(input: JSONObject): JSONObject {
        val output = JSONObject()
        for (key in input.keys()) {
            val value = input.getString(key)
            require(key.matches(Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) && !value.contains('\r') && !value.contains('\n'))
            require(!key.equals("Host", true) && !key.equals("Content-Length", true))
            output.put(key, value)
        }
        return output
    }

    companion object {
        const val TTL_MS = 120_000L
        const val EXPIRY_MARGIN_MS = 30_000L
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_ENTRIES = 3
        private val META = setOf("id", "title", "uploader", "uploader_id", "channel", "channel_id", "duration", "thumbnail",
            "extractor", "extractor_key", "webpage_url", "original_url", "display_id", "timestamp", "upload_date", "description", "is_live", "live_status")
        private val FORMAT = setOf("url", "manifest_url", "fragment_base_url", "format_id", "format", "ext", "protocol", "width", "height",
            "fps", "vcodec", "acodec", "abr", "tbr", "asr", "filesize", "filesize_approx", "format_note", "audio_ext", "video_ext",
            "language", "source_preference", "preference", "quality", "container", "has_drm", "dynamic_range", "resolution", "aspect_ratio",
            "audio_channels", "http_chunk_size", "manifest_stream_number", "is_dash_periods")
        private fun copy(source: JSONObject, keys: Set<String>) = JSONObject().apply {
            for (key in keys) if (source.has(key) && !source.isNull(key)) put(key, source.get(key))
        }
    }
}

object ExtractionSnapshots {
    val store = ExtractionSnapshotStore()

    /** Retain only display fields in the persistent quality cache, never signed media URLs/headers. */
    fun compactForCache(payload: String): String {
        val root = JSONObject(payload)
        val item = root.optJSONArray("entries")?.optJSONObject(0) ?: root
        val meta = JSONObject()
        for (key in listOf("id", "title", "uploader", "channel", "duration", "thumbnail", "extractor", "is_live")) {
            if (item.has(key) && !item.isNull(key)) meta.put(key, item.get(key))
        }
        for (key in listOf("playlist_title", "playlist_count")) if (root.has(key) && !root.isNull(key)) meta.put(key, root.get(key))
        val rows = JSONArray()
        val formats = item.optJSONArray("formats") ?: JSONArray()
        for (index in 0 until formats.length()) {
            val source = formats.getJSONObject(index)
            val row = JSONObject()
            for (key in listOf("format_id", "ext", "height", "fps", "vcodec", "acodec", "abr", "tbr", "filesize", "filesize_approx", "format_note")) {
                if (source.has(key) && !source.isNull(key)) row.put(key, source.get(key))
            }
            rows.put(row)
        }
        return "$meta\n$rows"
    }
}
