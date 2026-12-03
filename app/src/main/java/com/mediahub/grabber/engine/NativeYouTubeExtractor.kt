package com.mediahub.grabber.engine

import com.mediahub.grabber.FormatRow
import com.mediahub.grabber.Kind
import com.mediahub.grabber.MediaInfo
import com.mediahub.grabber.Ytdlp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

/**
 * Pure-Kotlin YouTube Innertube extractor (~250-500 ms, zero CPython startup).
 *
 * Queries YouTube's `/youtubei/v1/player` JSON endpoint directly to populate
 * exact video/audio formats, sizes, and metadata in a fraction of a second.
 * Falls back cleanly to yt-dlp if a video is age-gated, cipher-locked, or unavailable.
 */
object NativeYouTubeExtractor {

    private const val ENDPOINT = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"

    suspend fun extract(url: String): MediaInfo? = withContext(Dispatchers.IO) {
        val videoId = Ytdlp.youtubeId(url) ?: return@withContext null
        runCatching { fetchPlayer(videoId) }.getOrNull()
    }

    private fun fetchPlayer(videoId: String): MediaInfo? {
        val body = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "ANDROID_VR")
                    put("clientVersion", "1.60.19")
                    put("androidSdkVersion", 32)
                    put("hl", "en")
                    put("gl", "US")
                })
            })
        }.toString()

        val conn = (URI(ENDPOINT).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3000
            readTimeout = 4000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip")
        }
        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val status = root.optJSONObject("playabilityStatus")?.optString("status")
            if (status != "OK") return null

            val details = root.optJSONObject("videoDetails") ?: return null
            if (details.optBoolean("isLiveContent", false)) return null

            val streaming = root.optJSONObject("streamingData") ?: return null
            val videos = LinkedHashMap<String, FormatRow>()
            val audios = LinkedHashMap<String, FormatRow>()

            fun parseArray(arr: JSONArray?, progressive: Boolean) {
                if (arr == null) return
                for (i in 0 until arr.length()) {
                    val f = arr.getJSONObject(i)
                    // Require direct URL (skip signatureCipher items so yt-dlp handles those)
                    if (!f.has("url")) continue
                    val itag = f.optInt("itag", 0)
                    if (itag <= 0) continue
                    val mime = f.optString("mimeType")
                    val size = f.optString("contentLength").toLongOrNull() ?: 0L
                    val bitrate = f.optLong("bitrate", 0L)

                    if (mime.startsWith("video/")) {
                        val h = f.optInt("height", 0)
                        val fps = f.optInt("fps", 0)
                        if (h <= 0) continue
                        val codec = mime.substringAfter("codecs=\"", "").substringBefore('"').substringBefore('.')
                        val key = "$h/$fps"
                        val score = (if (progressive) 1_000_000L else 0L) + bitrate / 1000L
                        val row = FormatRow(
                            kind = Kind.VIDEO,
                            formatId = itag.toString(),
                            label = Ytdlp.resLabel(h),
                            sub = buildString {
                                if (fps > 0) append("${fps}fps  ·  ")
                                if (codec.isNotEmpty()) append(codec).append("  ·  ")
                                append(if (progressive) "video+audio" else "merged")
                            },
                            size = size,
                            height = h,
                            fps = fps,
                            progressive = progressive,
                            score = score
                        )
                        val prev = videos[key]
                        if (prev == null || row.score > prev.score) videos[key] = row
                    } else if (mime.startsWith("audio/")) {
                        val abr = (bitrate / 1000L).toInt()
                        val ext = if (mime.contains("mp4")) "m4a" else "webm"
                        val codec = mime.substringAfter("codecs=\"", "").substringBefore('"').substringBefore('.')
                        val key = "$ext/${abr / 16}"
                        if (!audios.containsKey(key)) {
                            audios[key] = FormatRow(
                                kind = Kind.AUDIO,
                                formatId = itag.toString(),
                                label = if (abr > 0) "${abr}k" else ext,
                                sub = "${codec.ifEmpty { ext }}  ·  .$ext",
                                size = size,
                                height = 0,
                                fps = 0,
                                progressive = true,
                                score = abr.toLong()
                            )
                        }
                    }
                }
            }

            parseArray(streaming.optJSONArray("formats"), progressive = true)
            parseArray(streaming.optJSONArray("adaptiveFormats"), progressive = false)

            if (videos.isEmpty() && audios.isEmpty()) return null

            val title = details.optString("title").ifEmpty { "YouTube video" }
            val author = details.optString("author").ifEmpty { "YouTube" }
            val dur = details.optString("lengthSeconds").toIntOrNull() ?: 0
            val thumb = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

            MediaInfo.quick(
                title = title,
                uploader = author,
                thumbnail = thumb,
                videos = videos.values.sortedWith(compareByDescending<FormatRow> { it.height }.thenByDescending { it.fps }),
                audios = audios.values.sortedByDescending { it.score }
            ).let {
                // Preserve exact duration via reflection-free compact payload if needed, or quick()
                if (dur > 0) {
                    val meta = JSONObject().apply {
                        put("id", videoId); put("title", title); put("uploader", author)
                        put("duration", dur); put("thumbnail", thumb)
                    }
                    val fmtArr = JSONArray()
                    for (r in videos.values + audios.values) {
                        fmtArr.put(JSONObject().apply {
                            put("format_id", r.formatId)
                            put("ext", if (r.kind == Kind.AUDIO) "m4a" else "mp4")
                            put("height", r.height); put("fps", r.fps)
                            put("vcodec", if (r.kind == Kind.VIDEO) "avc1" else "none")
                            put("acodec", if (r.kind == Kind.AUDIO || r.progressive) "mp4a" else "none")
                            put("abr", if (r.kind == Kind.AUDIO) r.score else 0)
                            put("tbr", r.score)
                            if (r.size > 0) put("filesize", r.size)
                        })
                    }
                    MediaInfo.parseCompact("$meta\n$fmtArr")
                } else it
            }
        } finally {
            conn.disconnect()
        }
    }
}
