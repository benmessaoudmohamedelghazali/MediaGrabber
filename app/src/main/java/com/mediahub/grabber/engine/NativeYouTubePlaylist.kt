package com.mediahub.grabber.engine

import com.mediahub.grabber.Diag
import com.mediahub.grabber.Playlist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

/**
 * Pure-Kotlin YouTube playlist loader via Innertube `/youtubei/v1/browse`.
 *
 * Fetches up to ~100-200 playlist items in a single ~0.5-1.5 s HTTP call
 * without booting CPython + `yt-dlp --flat-playlist`.
 */
object NativeYouTubePlaylist {

    private const val BROWSE_ENDPOINT = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"

    fun playlistId(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (!(host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be")) return null
        val q = uri.rawQuery ?: return null
        for (part in q.split('&')) {
            val idx = part.indexOf('=')
            if (idx > 0 && part.substring(0, idx) == "list") {
                val id = part.substring(idx + 1).trim()
                if (id.isNotEmpty() && !id.startsWith("RD")) return id
            }
        }
        return null
    }

    suspend fun fetch(url: String): List<Playlist.Item>? = withContext(Dispatchers.IO) {
        val listId = playlistId(url) ?: return@withContext null
        runCatching {
            val body = JSONObject().apply {
                put("browseId", if (listId.startsWith("VL")) listId else "VL$listId")
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB")
                        put("clientVersion", "2.20260101.00.00")
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
            }.toString()

            val conn = (URI(BROWSE_ENDPOINT).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 3000
                readTimeout = 5000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-YouTube-Client-Name", "1")
                setRequestProperty("X-YouTube-Client-Version", "2.20260101.00.00")
            }
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode !in 200..299) {
                    Diag.add("native-list", "http ${conn.responseCode}")
                    return@runCatching null
                }
                val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val items = parseBrowseJson(root)
                if (items.isNotEmpty()) items else null
            } finally {
                conn.disconnect()
            }
        }.onFailure {
            Diag.add("native-list", "error: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    fun parseBrowseJson(root: JSONObject): List<Playlist.Item> {
        val out = ArrayList<Playlist.Item>()
        val seen = HashSet<String>()

        fun collect(node: Any?) {
            when (node) {
                is JSONObject -> {
                    val renderer = node.optJSONObject("playlistVideoRenderer")
                    if (renderer != null) {
                        val id = renderer.optString("videoId")
                        if (id.isNotEmpty() && seen.add(id)) {
                            val titleObj = renderer.optJSONObject("title")
                            val title = titleObj?.optString("simpleText").orEmpty().ifEmpty {
                                val runs = titleObj?.optJSONArray("runs")
                                buildString {
                                    if (runs != null) {
                                        for (i in 0 until runs.length()) {
                                            append(runs.optJSONObject(i)?.optString("text").orEmpty())
                                        }
                                    }
                                }
                            }.ifEmpty { "Video ${out.size + 1}" }
                            val dur = renderer.optString("lengthSeconds").toIntOrNull() ?: 0
                            val thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
                            out += Playlist.Item(
                                index = out.size + 1,
                                videoId = id,
                                title = title,
                                duration = dur,
                                url = "https://www.youtube.com/watch?v=$id",
                                thumb = thumb
                            )
                        }
                    } else {
                        val keys = node.keys()
                        while (keys.hasNext()) collect(node.opt(keys.next()))
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) collect(node.opt(i))
                }
            }
        }

        collect(root)
        return out
    }
}
