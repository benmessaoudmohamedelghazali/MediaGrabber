package com.mediahub.grabber.engine

import com.mediahub.grabber.ExtractionPolicy
import com.mediahub.grabber.Kind
import java.net.URI
import java.net.URLDecoder

/** RAM-only cache. Direct misses always retain the original yt-dlp selector. */
object DirectStreamCache {
    data class StreamCandidate(
        val formatId: String, val kind: Kind, val height: Int, val progressive: Boolean,
        val videoUrl: String, val audioUrl: String?, val ext: String,
        val headers: Map<String, String> = emptyMap(),
        val audioFormatId: String? = null, val audioExt: String = "m4a"
    )
    private val store = DirectStreamStore()
    fun put(url: String, title: String, candidates: List<StreamCandidate>) = store.put(url, candidates)
    fun find(url: String, formatId: String, kind: Kind, maxHeight: Int) = store.find(url, formatId, kind, maxHeight)
    fun select(url: String, selector: String, kind: Kind): StreamCandidate? {
        // Only generated, provable selectors enter the direct path. Leave complex selectors to yt-dlp.
        val first = selector.substringBefore('/')
        val exact = Regex("[A-Za-z0-9_-]+")
        if (exact.matches(first) && first !in setOf("best", "b", "bestaudio", "bestvideo")) {
            if (selector !in setOf(first, "$first/best", "$first/bestaudio")) return null
            return store.find(url, first, kind, 0)?.takeIf { it.progressive || kind == Kind.AUDIO }
        }
        val merged = Regex("([A-Za-z0-9_-]+)\\+bestaudio\\[ext=m4a]/\\1\\+bestaudio").matchEntire(selector)
        if (merged != null) return store.find(url, merged.groupValues[1], kind, 0)
            ?.takeIf { kind == Kind.VIDEO && !it.progressive && it.audioUrl != null && it.audioExt == "m4a" && it.ext == "mp4" }
        val pair = Regex("([A-Za-z0-9_-]+)\\+([A-Za-z0-9_-]+)").matchEntire(selector)
        if (pair != null) return store.find(url, pair.groupValues[1], kind, 0)
            ?.takeIf { kind == Kind.VIDEO && it.audioFormatId == pair.groupValues[2] && it.audioUrl != null && it.ext == "mp4" && it.audioExt == "m4a" }
        // Unqualified best presets cannot prove codec/bitrate preference; let yt-dlp decide.
        return null
    }
    fun invalidate(url: String) = store.invalidate(url)
    fun clear() = store.clear()
}

internal class DirectStreamStore(private val now: () -> Long = System::currentTimeMillis) {
    private data class Bucket(val at: Long, val until: Long, val items: List<DirectStreamCache.StreamCandidate>)
    private val map = LinkedHashMap<String, Bucket>(16, .75f, true)
    @Synchronized fun put(url: String, candidates: List<DirectStreamCache.StreamCandidate>) {
        val time = now()
        val valid = candidates.take(64).filter { StreamSafety.valid(it) }
        if (valid.isEmpty()) { invalidate(url); return }
        val expiry = valid.flatMap { listOfNotNull(it.videoUrl, it.audioUrl) }
            .map { StreamSafety.expiry(it) }.minOrNull() ?: Long.MAX_VALUE
        val until = minOf(time + 120_000L, if (expiry == Long.MAX_VALUE) expiry else expiry - 30_000L)
        if (until <= time) { invalidate(url); return }
        map[ExtractionPolicy.cacheKey(url)] = Bucket(time, until, valid)
        while (map.size > 32) map.remove(map.keys.first())
    }
    @Synchronized fun find(url: String, formatId: String, kind: Kind, maxHeight: Int): DirectStreamCache.StreamCandidate? {
        val key = ExtractionPolicy.cacheKey(url)
        val b = map[key] ?: return null
        val time = now()
        if (time < b.at || time >= b.until) { map.remove(key); return null }
        val list = b.items.filter { it.kind == kind && (kind != Kind.VIDEO || it.progressive || it.audioUrl != null) }
        if (formatId.isNotBlank()) return list.firstOrNull { it.formatId == formatId && (maxHeight <= 0 || it.height in 1..maxHeight) }
        return if (kind == Kind.AUDIO) list.firstOrNull()
        else list.filter { maxHeight <= 0 || it.height in 1..maxHeight }.maxByOrNull { it.height }
    }
    @Synchronized fun invalidate(url: String) { map.remove(ExtractionPolicy.cacheKey(url)) }
    @Synchronized fun clear() = map.clear()
    @Synchronized fun size() = map.size
}

internal object StreamSafety {
    fun webUrl(url: String): Boolean = runCatching {
        val u = URI(url)
        url.length <= 16_384 && u.scheme == "https" && !u.host.isNullOrBlank() && u.rawUserInfo == null && u.fragment == null
    }.getOrDefault(false)
    fun expiry(url: String): Long = runCatching {
        val values = URI(url).rawQuery.orEmpty().split('&').mapNotNull { part ->
            val p = part.split('=', limit = 2)
            if (URLDecoder.decode(p[0], "UTF-8").lowercase() !in setOf("expire", "expires", "exp")) null
            else {
                val seconds = p.getOrNull(1)?.let { URLDecoder.decode(it, "UTF-8").toLongOrNull() }
                if (seconds == null || seconds !in 1..(Long.MAX_VALUE / 1000)) 0L else seconds * 1000
            }
        }
        values.minOrNull() ?: Long.MAX_VALUE
    }.getOrDefault(0L)
    fun valid(c: DirectStreamCache.StreamCandidate): Boolean =
        webUrl(c.videoUrl) && (c.audioUrl == null || webUrl(c.audioUrl)) &&
            c.ext in setOf("mp4", "m4a", "webm", "mp3", "opus", "ogg") &&
            c.audioExt in setOf("m4a", "webm", "opus") && c.formatId.length in 1..128 &&
            c.headers.size <= 8 && c.headers.all { (k, v) ->
                k.lowercase() in setOf("user-agent", "referer", "origin", "accept") &&
                    v.length <= 2048 && v.none { it < ' ' || it == '\u007f' }
            }
}
