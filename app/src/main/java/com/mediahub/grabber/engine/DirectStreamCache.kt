package com.mediahub.grabber.engine

import com.mediahub.grabber.ExtractionPolicy
import com.mediahub.grabber.Kind
import java.util.concurrent.ConcurrentHashMap

/**
 * Short-lived in-memory store of direct stream URLs resolved by native Kotlin
 * extractors (`NativeYouTubeExtractor`, `SocialExtractors`).
 *
 * When a user starts a download (or a batch item resolves natively),
 * `DownloadService` can hand these direct URLs straight to `libaria2c.so`
 * without booting CPython + `yt-dlp` a second time.
 */
object DirectStreamCache {

    private const val TTL_MS = 20L * 60 * 1000L

    data class StreamCandidate(
        val formatId: String,
        val kind: Kind,
        val height: Int,
        val progressive: Boolean,
        val videoUrl: String,
        val audioUrl: String?,
        val ext: String,
        val headers: Map<String, String> = emptyMap()
    )

    private data class Bucket(
        val title: String,
        val createdAt: Long,
        val items: List<StreamCandidate>
    )

    private val map = ConcurrentHashMap<String, Bucket>()

    fun put(url: String, title: String, candidates: List<StreamCandidate>) {
        if (candidates.isEmpty()) return
        val key = ExtractionPolicy.cacheKey(url)
        map[key] = Bucket(title, System.currentTimeMillis(), candidates)
        if (map.size > 128) prune()
    }

    fun find(url: String, formatId: String, kind: Kind, maxHeight: Int): StreamCandidate? {
        val key = ExtractionPolicy.cacheKey(url)
        val bucket = map[key] ?: return null
        if (System.currentTimeMillis() - bucket.createdAt > TTL_MS) {
            map.remove(key)
            return null
        }
        val list = bucket.items
        if (list.isEmpty()) return null

        // Exact formatId match (from quality picker)
        if (formatId.isNotBlank()) {
            list.firstOrNull { it.formatId == formatId }?.let { return it }
        }

        return if (kind == Kind.AUDIO) {
            list.filter { it.kind == Kind.AUDIO }.firstOrNull()
                ?: list.firstOrNull { !it.audioUrl.isNullOrBlank() }?.let {
                    it.copy(kind = Kind.AUDIO, videoUrl = it.audioUrl!!, audioUrl = null, ext = "m4a")
                }
        } else {
            val videos = list.filter { it.kind == Kind.VIDEO }
            val bounded = if (maxHeight > 0) videos.filter { it.height in 1..maxHeight } else videos
            bounded.maxByOrNull { it.height } ?: videos.maxByOrNull { it.height }
        }
    }

    fun clear() = map.clear()

    private fun prune() {
        val now = System.currentTimeMillis()
        for ((k, v) in map) {
            if (now - v.createdAt > TTL_MS) map.remove(k)
        }
    }
}
