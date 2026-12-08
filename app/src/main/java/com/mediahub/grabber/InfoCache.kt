package com.mediahub.grabber

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Small on-disk cache of link → metadata, so re-opening the same link (or
 * tapping it twice) is instant instead of a fresh 1–2 s extraction.
 * Only the compact format list is cached for one hour, not direct stream URLs.
 */
object InfoCache {

    private const val TTL_MS = 60 * 60 * 1000L      // 1 hour
    private const val MAX_ENTRIES = 40
    private const val FILE = "info_cache.json"

    private data class Entry(val at: Long, val payload: String)

    private val mem = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var loaded = false
    private val native = LinkedHashMap<String, Pair<Long, MediaInfo>>(16, 0.75f, true)
    @Synchronized fun putNative(url: String, info: MediaInfo) {
        native[key(url)] = System.nanoTime() to info
        while (native.size > MAX_ENTRIES) native.remove(native.keys.first())
    }

    private fun key(url: String): String = ExtractionPolicy.cacheKey(url)

    @Synchronized
    fun get(ctx: Context, url: String): MediaInfo? {
        val k = key(url)
        native[k]?.let { (at, info) ->
            if (System.nanoTime() - at in 0..300_000_000_000L) return info
            native.remove(k)
        }
        val hit = mem[k]
        if (hit != null && System.currentTimeMillis() - hit.at < TTL_MS) {
            runCatching { return MediaInfo.parseCompact(hit.payload) }
        }
        ensureLoaded(ctx)
        val e = mem[k] ?: return null
        if (System.currentTimeMillis() - e.at > TTL_MS) { mem.remove(k); return null }
        return runCatching { MediaInfo.parseCompact(e.payload) }.getOrNull()
    }

    @Synchronized
    fun put(ctx: Context, url: String, payload: String) {
        ensureLoaded(ctx)
        val k = key(url)
        mem[k] = Entry(System.currentTimeMillis(), payload)
        while (mem.size > MAX_ENTRIES) {
            val oldest = mem.entries.minByOrNull { it.value.at }?.key ?: break
            mem.remove(oldest)
        }
        persist(ctx)
    }

    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val f = File(ctx.filesDir, FILE)
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val k = o.optString("k")
                val at = o.optLong("at")
                val p = o.optString("p")
                if (k.isNotEmpty() && p.isNotEmpty() && System.currentTimeMillis() - at < TTL_MS) {
                    mem[k] = Entry(at, p)
                }
            }
        }
    }

    private fun persist(ctx: Context) {
        runCatching {
            val arr = JSONArray()
            mem.entries.sortedByDescending { it.value.at }.take(MAX_ENTRIES).forEach { (k, v) ->
                arr.put(JSONObject().put("k", k).put("at", v.at).put("p", v.payload))
            }
            File(ctx.filesDir, FILE).writeText(arr.toString())
        }
    }

    // ------------------------------------------------------- failure memory
    private const val FAIL_TTL_MS = 10 * 60 * 1000L   // 10 minutes

    private val failures = HashMap<String, Long>()

    /** Records that a read just failed, so the next attempt stays instant. */
    @Synchronized
    fun setFailed(url: String) {
        failures[key(url)] = System.currentTimeMillis()
    }

    /** True when this link failed within the last 10 minutes. */
    @Synchronized
    fun recentlyFailed(ctx: Context, url: String): Boolean {
        val at = failures[key(url)] ?: return false
        if (System.currentTimeMillis() - at > FAIL_TTL_MS) { failures.remove(key(url)); return false }
        return true
    }

    fun clear(ctx: Context) {
        synchronized(this) { mem.clear(); native.clear(); failures.clear() }
        com.mediahub.grabber.engine.PhotoPosts.clear()
        runCatching { File(ctx.filesDir, FILE).delete() }
    }
}
