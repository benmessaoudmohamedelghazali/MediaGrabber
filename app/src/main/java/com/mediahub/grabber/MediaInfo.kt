package com.mediahub.grabber

import org.json.JSONObject

/**
 * Parsed yt-dlp metadata. We read the JSON directly instead of relying on the
 * library's `VideoInfo` mapper: that mapper only exposes `formats` and silently
 * returns an empty list for playlist-shaped responses — which is exactly why the
 * quality picker came up empty before.
 */
class MediaInfo private constructor(
    val title: String,
    val uploader: String,
    val durationSec: Int,
    val thumbnail: String?,
    val isCollection: Boolean,
    val collectionCount: Int,
    val videos: List<FormatRow>,
    val audios: List<FormatRow>,
    val images: List<FormatRow> = emptyList()
) : java.io.Serializable {
    val hasFormats get() = videos.isNotEmpty() || audios.isNotEmpty() || images.isNotEmpty()

    companion object {

        /** Fast-path instance built without any extraction. */
        fun quick(
            title: String,
            uploader: String,
            thumbnail: String?,
            videos: List<FormatRow>,
            audios: List<FormatRow>,
            images: List<FormatRow> = emptyList()
        ) = MediaInfo(
            title = title, uploader = uploader, durationSec = 0,
            thumbnail = thumbnail, isCollection = false, collectionCount = 0,
            videos = videos, audios = audios, images = images
        )


        /** Route A: adapt the library's mapped object. */
        fun fromVideoInfo(v: com.yausername.youtubedl_android.mapper.VideoInfo): MediaInfo {
            val formats = v.formats
            val videos = Ytdlp.videoRows(formats)
            val audios = Ytdlp.audioRows(formats)
            return MediaInfo(
                title = (v.title ?: "").ifEmpty { v.fulltitle ?: "" }.ifEmpty { "Untitled" },
                uploader = (v.uploader ?: "").ifEmpty { v.uploaderId ?: "" }.ifEmpty { v.extractorKey ?: "" },
                durationSec = v.duration,
                thumbnail = v.thumbnail,
                isCollection = false,
                collectionCount = 0,
                videos = videos,
                audios = audios
            )
        }

        /**
         * Parses the compact payload produced by the Rust-planned `--print`
         * pair: line 1 = metadata object, line 2 = trimmed format array.
         * A full `-J` dump (single object with `formats`/`_type`) is also accepted.
         */
        fun parseCompact(text: String): MediaInfo {
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.isEmpty()) throw IllegalStateException("the site returned no data")

            val first = runCatching { JSONObject(lines[0]) }.getOrNull()
                ?: throw IllegalStateException("unreadable metadata")

            // Full dump: one object that owns its own formats/entries.
            if (lines.size == 1 && (first.has("formats") || first.has("_type") || first.has("entries"))) {
                return parse(text)
            }

            // Compact: metadata line (+ optional format-array line).
            val formats = if (lines.size > 1) {
                runCatching { org.json.JSONArray(lines[1]) }.getOrNull()
            } else null

            return build(first, formats)
        }

        /** Shared builder for compact metadata + optional format array. */
        private fun build(meta: JSONObject, formatArray: org.json.JSONArray?): MediaInfo {
            val duration = meta.optDouble("duration", 0.0)
            var videos = parseFormats(formatArray, Kind.VIDEO, duration)
            var audios = parseFormats(formatArray, Kind.AUDIO, duration)

            // Extractors that only expose one stream: synthesise a row so the
            // picker never comes up empty.
            if (videos.isEmpty() && audios.isEmpty()) {
                synthFromTopLevel(meta, duration)?.let { (isVideo, row) ->
                    if (isVideo) videos = listOf(row) else audios = listOf(row)
                }
            }

            val pcount = meta.optInt("playlist_count", 0)
            val ptitle = meta.optString("playlist_title")
            val isCollection = pcount > 0 || ptitle.isNotEmpty()

            return MediaInfo(
                title = meta.optString("title").ifEmpty { ptitle }.ifEmpty { "Untitled" },
                uploader = meta.optString("uploader")
                    .ifEmpty { meta.optString("channel") }
                    .ifEmpty { meta.optString("extractor") },
                durationSec = duration.toInt().coerceAtLeast(0),
                thumbnail = meta.optString("thumbnail").ifEmpty { null },
                isCollection = isCollection,
                collectionCount = pcount,
                videos = videos,
                audios = audios
            )
        }

        fun parse(json: String): MediaInfo {
            val root = JSONObject(json)
            val collection = isCollectionJson(root)

            // Real item = the first entry when this is a playlist/channel feed.
            val item: JSONObject = if (collection) {
                root.optJSONArray("entries")?.optJSONObject(0) ?: root
            } else root

            val rawFormats = item.optJSONArray("formats") ?: root.optJSONArray("formats")

            val duration = item.optDouble("duration", root.optDouble("duration", 0.0))
            var videos = parseFormats(rawFormats, Kind.VIDEO, duration)
            var audios = parseFormats(rawFormats, Kind.AUDIO, duration)

            // Some extractors return only top-level fields and no `formats`.
            if (videos.isEmpty() && audios.isEmpty()) {
                synthFromTopLevel(item, duration)?.let { (isVideo, row) ->
                    if (isVideo) videos = listOf(row) else audios = listOf(row)
                }
            }

            val entriesCount = root.optInt("playlist_count", 0)
                .let { if (it > 0) it else root.optJSONArray("entries")?.length() ?: 0 }

            return MediaInfo(
                title = (item.optString("title").ifEmpty { root.optString("title") }).ifEmpty { "Untitled" },
                uploader = item.optString("uploader")
                    .ifEmpty { item.optString("channel") }
                    .ifEmpty { root.optString("uploader") }
                    .ifEmpty { root.optString("channel") }
                    .ifEmpty { root.optString("id") },
                durationSec = duration.toInt().coerceAtLeast(0),
                thumbnail = item.optString("thumbnail").ifEmpty { null },
                isCollection = collection,
                collectionCount = if (collection) maxOf(entriesCount, 1) else 0,
                videos = videos,
                audios = audios
            )
        }

        /** Builds one row from `url`/`format_id`/`height`/`ext` at the top level. */
        private fun synthFromTopLevel(o: JSONObject, parentDuration: Double = 0.0): Pair<Boolean, FormatRow>? {
            val formatId = o.optString("format_id")
            if (formatId.isEmpty() || o.optString("url").isEmpty()) return null
            val h = o.optInt("height", 0)
            val ext = o.optString("ext", "mp4")
            val isVideo = h > 0 || o.optString("vcodec", "") !in listOf("", "none") ||
                ext in listOf("mp4", "webm", "mkv")
            val exactSize = o.optLong("filesize", 0L).takeIf { it > 0 }
            val reportedApprox = o.optLong("filesize_approx", 0L).takeIf { it > 0 }
            val duration = o.optDouble("duration", parentDuration)
            val rate = o.optDouble("tbr", 0.0).takeIf { it > 0 }
                ?: o.optDouble("abr", 0.0)
            val size = exactSize ?: reportedApprox ?: estimateBytes(rate, duration)
            val estimated = exactSize == null && size > 0
            val hasAudio = o.optString("acodec", "").let { it.isNotEmpty() && it != "none" }
            return if (isVideo) {
                true to FormatRow(
                    kind = Kind.VIDEO,
                    formatId = formatId,
                    label = Ytdlp.resLabel(h, o.optString("format_note")),
                    sub = "${o.optString("vcodec", "video").substringBefore('.')}  ·  .$ext  ·  ${if (hasAudio) "video+audio" else "video only"}",
                    size = size, height = h, estimated = estimated,
                    fps = o.optDouble("fps", 0.0).toInt(),
                    progressive = hasAudio,
                    score = o.optDouble("tbr", 0.0).toLong()
                )
            } else {
                false to FormatRow(
                    kind = Kind.AUDIO,
                    formatId = formatId,
                    label = o.optDouble("abr", 0.0).toInt().let { if (it > 0) "${it}k" else ext },
                    sub = "${o.optString("acodec", "audio").substringBefore('.')}  ·  .$ext",
                    size = size, height = 0, fps = 0, progressive = true, estimated = estimated,
                    score = o.optDouble("abr", 0.0).toLong()
                )
            }
        }

        /** Playlist / channel / feed shaped JSON. */
        private fun isCollectionJson(o: JSONObject): Boolean {
            if (o.has("entries") && (o.optJSONArray("entries")?.length() ?: 0) > 0) return true
            val t = o.optString("_type")
            return t == "playlist" || t == "multi_video"
        }

        /** Convert yt-dlp's kbit/s bitrate and duration into an explicitly approximate byte count. */
        private fun estimateBytes(bitrateKbps: Double, durationSeconds: Double): Long {
            if (!bitrateKbps.isFinite() || !durationSeconds.isFinite() ||
                bitrateKbps <= 0.0 || durationSeconds <= 0.0
            ) return 0L
            val estimate = bitrateKbps * 1000.0 / 8.0 * durationSeconds
            return if (estimate.isFinite() && estimate in 1.0..(Long.MAX_VALUE.toDouble() / 2.0)) {
                estimate.toLong()
            } else 0L
        }

        private fun parseFormats(arr: org.json.JSONArray?, kind: Kind, parentDuration: Double = 0.0): List<FormatRow> {
            if (arr == null) return emptyList()
            val best = LinkedHashMap<String, FormatRow>()

            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                val vcodec = f.optString("vcodec", "")
                val acodec = f.optString("acodec", "")
                val hasVideo = vcodec.isNotEmpty() && vcodec != "none"
                val hasAudio = acodec.isNotEmpty() && acodec != "none"
                // Skip storyboard / image "formats" (no real codec)
                if (!hasVideo && !hasAudio) continue

                val id = f.optString("format_id")
                if (id.isEmpty()) continue
                val h = f.optInt("height", 0)
                val fps = f.optDouble("fps", 0.0).toInt()
                val tbr = f.optDouble("tbr", 0.0)
                val abr = f.optDouble("abr", 0.0)
                val exactSize = f.optLong("filesize", 0L).takeIf { it > 0 }
                val reportedApprox = f.optLong("filesize_approx", 0L).takeIf { it > 0 }
                    ?: f.optJSONObject("filesize_est")?.let { estimate ->
                        val video = estimate.optLong("video", 0L)
                        val audio = estimate.optLong("audio", 0L)
                        val combined = if (hasAudio && video > 0) video + audio else if (kind == Kind.VIDEO) video else audio
                        combined.takeIf { it > 0 }
                    }
                val streamDuration = f.optDouble("duration", parentDuration).takeIf { it > 0 } ?: parentDuration
                val rate = if (kind == Kind.VIDEO) tbr else if (abr > 0) abr else tbr
                val computedEstimate = estimateBytes(rate, streamDuration)
                val size = exactSize ?: reportedApprox ?: computedEstimate
                val estimated = exactSize == null && size > 0
                val ext = f.optString("ext", "?")
                val note = f.optString("format_note", "")

                if (kind == Kind.VIDEO) {
                    if (!hasVideo) continue
                    val key = "$h/$fps"
                    val row = FormatRow(
                        kind = Kind.VIDEO,
                        formatId = id,
                        label = Ytdlp.resLabel(h, note),
                        sub = buildString {
                            if (fps > 0) append("${fps}fps  ·  ")
                            append(vcodec.substringBefore('.'))
                            append("  ·  .")
                            append(ext)
                            append(if (hasAudio) "  ·  video+audio" else "  ·  video only")
                        },
                        size = size,
                        height = h,
                        estimated = estimated,
                        fps = fps,
                        progressive = hasAudio,
                        score = (if (hasAudio) 1_000_000L else 0L) + tbr.toLong()
                    )
                    val prev = best[key]
                    if (prev == null || row.score > prev.score) best[key] = row
                } else {
                    if (!hasAudio) continue
                    if (hasVideo) continue              // audio-only rows only
                    val abr = f.optDouble("abr", 0.0).toInt()
                    val key = "$ext/${abr / 16}"
                    if (best.containsKey(key)) continue
                    best[key] = FormatRow(
                        kind = Kind.AUDIO,
                        formatId = id,
                        label = if (abr > 0) "${abr}k" else ext,
                        sub = "${acodec.substringBefore('.')}  ·  .$ext",
                        size = size,
                        height = 0,
                        estimated = estimated,
                        fps = 0,
                        progressive = true,
                        score = abr.toLong()
                    )
                }
            }

            val rows = best.values.toList()
            return if (kind == Kind.VIDEO)
                rows.sortedWith(compareByDescending<FormatRow> { it.height }.thenByDescending { it.fps })
            else rows.sortedByDescending { it.score }
        }
    }
}
