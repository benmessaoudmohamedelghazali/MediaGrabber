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
        val audioFormatId: String? = null, val audioExt: String = "m4a",
        val vcodec: String = ""
    )
    private val store = DirectStreamStore()
    fun put(url: String, title: String, candidates: List<StreamCandidate>) = store.put(url, candidates)
    fun find(url: String, formatId: String, kind: Kind, maxHeight: Int) = store.find(url, formatId, kind, maxHeight)
    fun select(url: String, selector: String, kind: Kind): StreamCandidate? {
        if (kind == Kind.AUDIO) {
            // MP3 ("ba/b") or best m4a presets from AudioOptions / ExtractionPolicy.formatSelector.
            if (selector in setOf("ba/b", "ba/b/bestaudio", "ba[ext=m4a]/ba/b")) {
                return store.findBestAudio(url, "m4a")
            }
            val audioChain = Regex("([A-Za-z0-9_-]+)/ba\\[ext=m4a]/ba/b").matchEntire(selector)
            if (audioChain != null) {
                return store.find(url, audioChain.groupValues[1], kind, 0)
                    ?.takeIf { it.progressive && it.audioUrl == null }
                    ?: store.findBestAudio(url, "m4a")
            }
        }
        if (kind == Kind.VIDEO && selector == "18/b[height<=360]/b") {
            return store.find(url, "18", kind, 360)?.takeIf { it.progressive && it.ext == "mp4" }
                ?: store.findMp4Video(url, maxHeight = 360, avc1Only = false)
        }
        if (kind == Kind.VIDEO) {
            val maxH = when {
                selector == com.mediahub.grabber.ExtractionPolicy.BEST_H264_SELECTOR -> 0
                else -> Regex("bv\\*\\[vcodec\\^=avc1\\]\\[height<=(\\d+)\\]").find(selector)
                    ?.groupValues?.get(1)?.toIntOrNull()
                    ?.takeIf { selector == com.mediahub.grabber.ExtractionPolicy.h264MergeChain(it) } ?: -1
            }
            if (maxH >= 0) return store.findMp4Video(url, maxHeight = maxH, avc1Only = true)
        }
        // Only generated, provable selectors enter the direct path. Leave complex selectors to yt-dlp.
        // `store.find` already guarantees VIDEO candidates are muxed (progressive) or carry companion audioUrl.
        val first = selector.substringBefore('/')
        val exact = Regex("[A-Za-z0-9_-]+")
        if (exact.matches(first) && first !in setOf("best", "b", "bestaudio", "bestvideo")) {
            if (selector !in setOf(first, "$first/best", "$first/bestaudio")) return null
            return store.find(url, first, kind, 0)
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
    companion object {
        const val SHORT_TTL_MS = 120_000L
        const val EXPIRE_TTL_MAX_MS = 30L * 60L * 1000L
    }
    private data class Bucket(val at: Long, val until: Long, val items: List<DirectStreamCache.StreamCandidate>)
    private val map = LinkedHashMap<String, Bucket>(16, .75f, true)
    @Synchronized fun put(url: String, candidates: List<DirectStreamCache.StreamCandidate>) {
        val time = now()
        if (time < 0L) { invalidate(url); return }
        val valid = candidates.take(64).filter { StreamSafety.valid(it) }
        if (valid.isEmpty()) { invalidate(url); return }
        // StreamSafety.expiry converts `expire` Unix seconds to epoch milliseconds (seconds * 1000).
        val expiry = valid.flatMap { listOfNotNull(it.videoUrl, it.audioUrl) }
            .map { StreamSafety.expiry(it) }.minOrNull() ?: Long.MAX_VALUE
        val allHaveExpire = valid.all { c ->
            StreamSafety.hasExpireParam(c.videoUrl) && (c.audioUrl == null || StreamSafety.hasExpireParam(c.audioUrl))
        }
        val maxTtl = if (allHaveExpire) EXPIRE_TTL_MAX_MS else SHORT_TTL_MS
        val until = minOf(time + maxTtl, if (expiry == Long.MAX_VALUE) expiry else expiry - 30_000L)
        if (until <= time) { invalidate(url); return }
        map[ExtractionPolicy.cacheKey(url)] = Bucket(time, until, valid)
        while (map.size > 32) map.remove(map.keys.first())
    }
    @Synchronized fun findBestAudio(url: String, preferExt: String = "m4a"): DirectStreamCache.StreamCandidate? {
        val key = ExtractionPolicy.cacheKey(url)
        val b = map[key] ?: return null
        val time = now()
        if (time < b.at || time >= b.until) { map.remove(key); return null }
        val list = b.items.filter { it.kind == Kind.AUDIO && it.progressive && it.audioUrl == null }
        return list.firstOrNull { it.ext == preferExt } ?: list.firstOrNull()
    }
    @Synchronized fun findMp4Video(url: String, maxHeight: Int, avc1Only: Boolean): DirectStreamCache.StreamCandidate? {
        val key = ExtractionPolicy.cacheKey(url)
        val b = map[key] ?: return null
        val time = now()
        if (time < b.at || time >= b.until) { map.remove(key); return null }
        return b.items.filter {
            it.kind == Kind.VIDEO && it.ext == "mp4" &&
                (!avc1Only || it.vcodec.startsWith("avc1")) &&
                (it.progressive || (it.audioUrl != null && it.audioExt == "m4a")) &&
                (maxHeight <= 0 || it.height in 1..maxHeight)
        }.maxWithOrNull(compareBy<DirectStreamCache.StreamCandidate> { it.height }.thenBy { it.progressive })
    }
    @Synchronized fun find(url: String, formatId: String, kind: Kind, maxHeight: Int): DirectStreamCache.StreamCandidate? {
        val key = ExtractionPolicy.cacheKey(url)
        val b = map[key] ?: return null
        val time = now()
        if (time < b.at || time >= b.until) { map.remove(key); return null }
        val list = b.items.filter {
            it.kind == kind && (kind != Kind.VIDEO || it.progressive || (it.audioUrl != null && it.ext == "mp4" && it.audioExt == "m4a"))
        }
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
    /** True only when the URL has an `expire` query parameter (the long-lived googlevideo expiry field). */
    fun hasExpireParam(url: String): Boolean = runCatching {
        URI(url).rawQuery.orEmpty().split('&').any { part ->
            URLDecoder.decode(part.substringBefore('='), "UTF-8").lowercase() == "expire"
        }
    }.getOrDefault(false)
    fun valid(c: DirectStreamCache.StreamCandidate): Boolean =
        webUrl(c.videoUrl) && (c.audioUrl == null || webUrl(c.audioUrl)) &&
            c.ext in setOf("mp4", "m4a", "webm", "mp3", "opus", "ogg") &&
            c.audioExt in setOf("m4a", "webm", "opus") && c.formatId.length in 1..128 &&
            c.headers.size <= 8 && c.headers.all { (k, v) ->
                k.lowercase() in setOf("user-agent", "referer", "origin", "accept") &&
                    v.length <= 2048 && v.none { it < ' ' || it == '\u007f' }
            }
}
