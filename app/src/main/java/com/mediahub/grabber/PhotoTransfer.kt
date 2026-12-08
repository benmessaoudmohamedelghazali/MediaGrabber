package com.mediahub.grabber

import com.mediahub.grabber.engine.PhotoPosts
import com.mediahub.grabber.engine.StreamSafety
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Photo-only transfer. No FFmpeg, video selectors, covers or third-party proxy service. */
object PhotoTransfer {
    const val MAX_BYTES = 40L * 1024 * 1024
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "photo-transfer").apply { isDaemon = true } }
    /** Reject HTML/login responses and do not trust extensions or Content-Type alone. */
    fun extension(bytes: ByteArray): String? {
        fun at(i: Int) = bytes.getOrNull(i)?.toInt()?.and(255) ?: -1
        fun ascii(start: Int, value: String) = value.indices.all { at(start + it) == value[it].code }
        return when {
            at(0) == 255 && at(1) == 216 && at(2) == 255 -> "jpg"
            at(0) == 137 && ascii(1, "PNG\r\n\u001a\n") -> "png"
            ascii(0, "GIF87a") || ascii(0, "GIF89a") -> "gif"
            ascii(0, "RIFF") && ascii(8, "WEBP") -> "webp"
            ascii(4, "ftyp") && (ascii(8, "avif") || ascii(8, "avis")) -> "avif"
            ascii(4, "ftyp") && (ascii(8, "heic") || ascii(8, "heix") || ascii(8, "mif1")) -> "heic"
            else -> null
        }
    }
    fun download(job: Job, dir: File, active: () -> Boolean, progress: (Float) -> Unit): Boolean {
        require(job.kind == Kind.IMAGE)
        val post = runBlocking { PhotoPosts.extract(job.url, 8000, { !active() }) }
            ?: error("No publicly accessible post photos found. The post may require login or use an unsupported page layout.")
        val selected = if (job.selector == "photos-all") post.photos.mapIndexed { i, p -> (i + 1) to p }
            else {
                val number = job.selector.removePrefix("photo-").toIntOrNull() ?: error("Invalid photo selection")
                listOf(number to (post.photos.getOrNull(number - 1) ?: error("The selected photo is no longer available. Inspect the post again.")))
            }
        for ((i, item) in selected) {
            if (!active()) return false
            val title = job.title.replace(Regex("[^\\p{L}\\p{N} _-]"), "_").take(80).trim().ifBlank { "Photo" }
            val base = title + "-%03d".format(java.util.Locale.ROOT, i)
            val existing = dir.listFiles()?.firstOrNull { it.nameWithoutExtension == base && JobFiles.publishable(dir, it, Kind.IMAGE) }
            if (existing != null && existing.length() > 0) continue // Completed staging survives pause/retry.
            transfer(item.url, dir, base, active, progress = { fraction -> progress(fraction) })
        }
        return active()
    }
    internal fun transfer(initialUrl: String, dir: File, base: String, active: () -> Boolean, progress: (Float) -> Unit,
        open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
        publicHost: (String) -> Boolean = { host -> java.net.InetAddress.getAllByName(host).all {
            !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isSiteLocalAddress && !it.isMulticastAddress
        } }
    ) {
        var url = initialUrl
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3)
        for (redirect in 0..4) {
            check(StreamSafety.webUrl(url)) { "Unsupported photo address" }
            val uri = URI(url)
            // Public-photo transfers must not follow links to local/loopback networks.
            check(publicHost(uri.host)) { "Non-public photo destination" }
            check(active()) { "Photo transfer stopped" }
            val conn = open(uri)
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10000; conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            conn.setRequestProperty("Accept", "image/avif,image/webp,image/*;q=0.9,*/*;q=0.5")
            // No cookies, credentials or Referer are forwarded across hosts.
            val watchdog = timer.scheduleAtFixedRate({
                if (!active() || System.nanoTime() >= deadline) conn.disconnect()
            }, 75, 75, TimeUnit.MILLISECONDS)
            val partial = File(dir, "$base.part")
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    check(redirect < 4) { "Too many photo redirects" }
                    url = uri.resolve(conn.getHeaderField("Location") ?: error("Invalid redirect")).toString()
                    continue
                }
                check(code == 200) { "Photo request failed (HTTP $code). Inspect the post again if its link expired." }
                val length = conn.contentLengthLong
                check(length <= MAX_BYTES) { "Photo exceeds the 40 MB safety limit" }
                var copied = 0L
                var ext: String? = null
                conn.inputStream.use { input -> partial.outputStream().use { output ->
                    val prefix = ByteArray(32)
                    var count = 0
                    while (count < prefix.size) {
                        val n = input.read(prefix, count, prefix.size - count)
                        if (n < 0) break
                        count += n
                    }
                    ext = extension(prefix.copyOf(count))
                    check(ext != null) { "The site returned a login page, unsupported image or non-photo response" }
                    output.write(prefix, 0, count); copied += count
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        check(active() && System.nanoTime() < deadline) { "Photo transfer stopped or timed out" }
                        val n = input.read(buffer)
                        if (n < 0) break
                        check(copied + n <= MAX_BYTES) { "Photo exceeds the 40 MB safety limit" }
                        output.write(buffer, 0, n); copied += n
                        progress(if (length > 0) (100f * copied / length).coerceAtMost(99f) else 0f)
                    }
                } }
                check(copied > 32 && (length < 0 || copied == length)) { "Incomplete photo response" }
                check(active()) { "Photo transfer stopped" }
                check(partial.renameTo(File(dir, "$base.$ext"))) { "Could not finalize photo" }
                progress(100f)
                return
            } finally {
                watchdog.cancel(false); conn.disconnect()
                // Incomplete photos restart cleanly; a partial image is never published as finished.
                if (partial.exists()) partial.delete()
            }
        }
        error("Photo redirect failed")
    }
}
