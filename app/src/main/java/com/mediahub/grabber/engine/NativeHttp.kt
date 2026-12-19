package com.mediahub.grabber.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Shared native lookup budget, response bound and no automatic redirect/header forwarding. */
internal object NativeHttp {
    private data class State(val deadline: Long, val cancelled: () -> Boolean)
    private val state = ThreadLocal<State>()
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "native-http-budget").apply { isDaemon = true } }
    suspend fun <T> budget(timeoutMs: Long = 5_000, cancelled: () -> Boolean = { false }, block: () -> T): T = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        state.set(State(System.nanoTime() + timeoutMs.coerceAtLeast(1) * 1_000_000, { cancelled() || !ctx.isActive }))
        try { block().also { ctx.ensureActive() } } finally { state.remove() }
    }
    /** Lightweight public HEAD probe for a real Content-Length (for size labels). */
    fun contentLength(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 1_600): Long {
        val st = state.get() ?: return 0L
        if (st.cancelled()) return 0L
        if (!StreamSafety.webUrl(url)) return 0L
        val remaining = TimeUnit.NANOSECONDS.toMillis(st.deadline - System.nanoTime()).coerceAtMost(timeoutMs.toLong()).toInt()
        if (remaining <= 0) return 0L

        fun probe(method: String, range: Boolean): Long {
            val conn = URI(url).toURL().openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.requestMethod = method
            conn.connectTimeout = remaining
            conn.readTimeout = remaining
            headers.forEach { (key, value) ->
                require(key.lowercase() in setOf("user-agent", "referer", "origin", "accept"))
                require(value.length <= 2048 && value.none { it < ' ' || it == '\u007f' })
                conn.setRequestProperty(key, value)
            }
            if (range) conn.setRequestProperty("Range", "bytes=0-0")
            return try {
                val code = conn.responseCode
                if (code !in 200..299) return 0L
                val contentRange = conn.getHeaderField("Content-Range").orEmpty()
                val total = Regex("/(\\d+)$").find(contentRange)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val length = conn.getHeaderFieldLong("Content-Length", -1L)
                when {
                    total > 0 -> total
                    !range && length > 0 -> length
                    else -> 0L
                }
            } catch (_: Exception) {
                0L
            } finally {
                conn.disconnect()
            }
        }

        val head = probe("HEAD", range = false)
        if (head > 0 || st.cancelled() || System.nanoTime() >= st.deadline) return head
        return probe("GET", range = true)
    }

    /**
     * Fetch a public social-media page while following only same-platform HTTPS redirects.
     * This is deliberately separate from request(): it accepts no cookies, auth headers or
     * request body, and refuses redirects outside the originating platform family.
     */
    internal fun isSafePublicPageRedirect(fromUrl: String, toUrl: String): Boolean {
        val from = runCatching { URI(fromUrl) }.getOrNull() ?: return false
        val to = runCatching { URI(toUrl) }.getOrNull() ?: return false
        if (from.scheme != "https" || to.scheme != "https" || from.userInfo != null || to.userInfo != null) return false
        if (from.port !in setOf(-1, 443) || to.port !in setOf(-1, 443)) return false
        fun family(hostValue: String?): String? {
            val host = hostValue?.lowercase(java.util.Locale.ROOT) ?: return null
            return when {
                host == "instagram.com" || host.endsWith(".instagram.com") -> "instagram"
                host == "facebook.com" || host.endsWith(".facebook.com") || host == "fb.watch" -> "facebook"
                host == "reddit.com" || host.endsWith(".reddit.com") || host == "redd.it" || host.endsWith(".redd.it") -> "reddit"
                host == "tiktok.com" || host.endsWith(".tiktok.com") -> "tiktok"
                else -> null
            }
        }
        val sourceFamily = family(from.host) ?: return false
        return sourceFamily == family(to.host)
    }

    internal fun requestPublicPage(url: String, headers: Map<String, String> = emptyMap()): String? {
        val st = state.get() ?: error("Native request requires a budget")
        var current = runCatching { URI(url) }.getOrNull() ?: return null
        val origin = current.toString()
        if (!StreamSafety.webUrl(origin)) return null
        if (!isSafePublicPageRedirect(origin, origin)) return null
        val safeHeaders = setOf("user-agent", "accept")
        if (headers.keys.any { it.lowercase(java.util.Locale.ROOT) !in safeHeaders }) {
            throw IllegalArgumentException("Public page requests accept only User-Agent and Accept headers")
        }
        for (hop in 0..4) {
            if (st.cancelled()) throw kotlinx.coroutines.CancellationException("Native lookup cancelled")
            if (System.nanoTime() >= st.deadline) throw TimeoutException("Native lookup budget exhausted")
            if (!StreamSafety.webUrl(current.toString())) return null
            val remaining = TimeUnit.NANOSECONDS.toMillis(st.deadline - System.nanoTime()).coerceAtMost(2000).toInt()
            if (remaining <= 0) throw TimeoutException("Native lookup budget exhausted")
            val conn = current.toURL().openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = remaining
            conn.readTimeout = remaining
            headers.forEach { (key, value) ->
                require(value.length <= 8192 && value.none { it < ' ' || it == '\\u007f' })
                conn.setRequestProperty(key, value)
            }
            val watchdog = timer.scheduleAtFixedRate({
                if (st.cancelled() || System.nanoTime() >= st.deadline) conn.disconnect()
            }, 50, 50, TimeUnit.MILLISECONDS)
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    if (hop == 4) return null
                    val location = conn.getHeaderField("Location") ?: return null
                    val destination = current.resolve(location)
                    if (!isSafePublicPageRedirect(current.toString(), destination.toString())) return null
                    current = destination
                    continue
                }
                if (code !in 200..299) return null
                val bytes = java.io.ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        if (st.cancelled()) throw kotlinx.coroutines.CancellationException("Native lookup cancelled")
                        if (System.nanoTime() >= st.deadline) throw TimeoutException("Native lookup budget exhausted")
                        val n = input.read(buffer)
                        if (n < 0) break
                        check(bytes.size() + n <= 2 * 1024 * 1024) { "Native response too large" }
                        bytes.write(buffer, 0, n)
                    }
                }
                return bytes.toString("UTF-8")
            } finally {
                watchdog.cancel(false)
                conn.disconnect()
            }
        }
        return null
    }

    fun request(url: String, headers: Map<String, String> = emptyMap(), body: String? = null, bodyType: String = "application/json"): String? {
        val st = state.get() ?: error("Native request requires a budget")
        if (st.cancelled()) throw kotlinx.coroutines.CancellationException("Native lookup cancelled")
        val remaining = TimeUnit.NANOSECONDS.toMillis(st.deadline - System.nanoTime()).coerceAtMost(2000).toInt()
        if (remaining <= 0) throw TimeoutException("Native lookup budget exhausted")
        require(StreamSafety.webUrl(url)) { "Unsafe native endpoint" }
        val host = URI(url).host.lowercase()
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = remaining
        conn.readTimeout = remaining
        for ((k, v) in headers) {
            require(v.length <= 8192 && v.none { it < ' ' || it == '\u007f' })
            require(k.lowercase() !in setOf("cookie", "authorization") || host == "www.youtube.com")
            conn.setRequestProperty(k, v)
        }
        val watchdog = timer.scheduleAtFixedRate({
            if (st.cancelled() || System.nanoTime() >= st.deadline) conn.disconnect()
        }, 50, 50, TimeUnit.MILLISECONDS)
        try {
            if (body != null) {
                conn.requestMethod = "POST"; conn.doOutput = true
                require(bodyType in setOf("application/json", "application/x-www-form-urlencoded"))
                conn.setRequestProperty("Content-Type", bodyType)
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    if (st.cancelled()) throw kotlinx.coroutines.CancellationException("Native lookup cancelled")
                    if (System.nanoTime() >= st.deadline) throw TimeoutException("Native lookup budget exhausted")
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(bytes.size() + n <= 2 * 1024 * 1024) { "Native response too large" }
                    bytes.write(buffer, 0, n)
                }
            }
            return bytes.toString("UTF-8")
        } finally { watchdog.cancel(false); conn.disconnect() }
    }
}
