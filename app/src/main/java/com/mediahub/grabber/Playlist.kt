package com.mediahub.grabber

import org.json.JSONObject

/**
 * Playlist detection + listing.
 *
 * Detection happens on the URL alone (no network), so the picker can decide
 * immediately whether to show the video layout or the playlist layout. The list
 * itself is fetched in the background with `--flat-playlist`, which is ~1 API
 * call for 100 items instead of 100 resolutions.
 */
object Playlist {

    /** One entry of a playlist, before any quality is chosen. */
    data class Item(
        val index: Int,          // 1-based position, used for the download selector
        val videoId: String,
        val title: String,
        val duration: Int,
        val url: String,
        val thumb: String?
    )

    /** URL shapes that are a playlist (all list-like without an item id). */
    fun looksLikePlaylist(url: String): Boolean {
        val u = url.lowercase()
        // watch?v=X&list=Y is a *video inside* a playlist: video wins.
        if (u.contains("watch?") && (u.contains("v=") || u.contains("/watch/"))) return false
        return u.contains("/playlist") || u.contains("list=") ||
            u.contains("/channel/") || u.contains("/@") || u.contains("/user/") ||
            u.contains("/c/") || Regex("/(videos|shorts|streams)/?$").containsMatchIn(u)
    }

    /**
     * Parses the compact `--print` lines into items.
     * Every line is one JSON object; a line that fails is skipped, so one broken
     * entry can never hide the whole playlist.
     */
    fun parse(output: String): List<Item> {
        val out = ArrayList<Item>()
        var i = 0
        for (line in output.lineSequence()) {
            val t = line.trim()
            if (!t.startsWith("{")) continue
            val o = runCatching { JSONObject(t) }.getOrNull() ?: continue
            val id = o.optString("id").trim()
            val title = o.optString("title").trim().ifEmpty { id.ifEmpty { "Item" } }
            val url = o.optString("url").ifEmpty {
                if (id.isNotEmpty()) "https://www.youtube.com/watch?v=$id" else ""
            }
            val dur = o.optDouble("duration", 0.0).toInt()
            val thumb = o.optString("thumbnail").ifEmpty {
                if (id.length == 11) "https://i.ytimg.com/vi/$id/mqdefault.jpg" else ""
            }.ifEmpty { null }
            if (url.isEmpty()) continue
            i++
            out += Item(
                index = o.optInt("playlist_index", i).takeIf { it > 0 } ?: i,
                videoId = id,
                title = title,
                duration = dur,
                url = url,
                thumb = thumb
            )
        }
        return out
    }

    /** Stable id for a playlist entry, used as the list key in the UI. */
    fun key(item: Item): String = item.videoId.ifEmpty { item.url }
}

/**
 * Selection state for the playlist screen, kept pure so it can be unit-tested:
 * the UI only renders what this returns.
 */
class PlaylistSelection(private val items: List<Playlist.Item>) {

    private val chosen = LinkedHashSet<String>()

    val size: Int get() = items.size
    val selectedCount: Int get() = chosen.size
    val allSelected: Boolean get() = items.isNotEmpty() && chosen.size == items.size
    val noneSelected: Boolean get() = chosen.isEmpty()

    fun isSelected(item: Playlist.Item): Boolean = chosen.contains(Playlist.key(item))

    fun toggle(item: Playlist.Item) {
        val k = Playlist.key(item)
        if (!chosen.remove(k)) chosen.add(k)
    }

    /** "Select all" label flips once everything is on. */
    fun toggleAll() {
        if (allSelected) chosen.clear()
        else items.forEach { chosen.add(Playlist.key(it)) }
    }

    /** The user's picks, in playlist order. */
    fun selected(): List<Playlist.Item> =
        items.filter { chosen.contains(Playlist.key(it)) }

    /** Total duration of the selection, for the button label. */
    fun selectedDuration(): Int = selected().sumOf { it.duration }
}
