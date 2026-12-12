package com.mediahub.grabber

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Tiny dependency-free thumbnail loader (memory cache + rounded output). */
object Thumbs {

    private val cache = HashMap<String, Bitmap>()
    private val inFlight = HashMap<String, kotlinx.coroutines.Deferred<Bitmap?>>()
    private const val MAX = 24

    /**
     * Same image requested twice (list + detail screen) is fetched once: the
     * second caller awaits the first request instead of starting another.
     */
    suspend fun loadShared(
        scope: kotlinx.coroutines.CoroutineScope,
        url: String,
        widthPx: Int
    ): Bitmap? {
        synchronized(inFlight) { inFlight[url] }?.let { return runCatching { it.await() }.getOrNull() }
        val job = scope.async(Dispatchers.IO) { load(url, widthPx) }
        synchronized(inFlight) { inFlight[url] = job }
        val result = runCatching { job.await() }.getOrNull()
        synchronized(inFlight) { inFlight.remove(url) }
        return result
    }

    suspend fun load(url: String, widthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        synchronized(cache) { cache[url] }?.let { return@withContext it }
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android) MediaGrabber")
            }
            if (conn.responseCode !in 200..299) return@withContext null
            val bytes = conn.inputStream.use { it.readBytes() }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var scale = 1
            while (opts.outWidth / (scale * 2) >= widthPx && scale < 8) scale *= 2
            val dec = BitmapFactory.Options().apply { inSampleSize = scale }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dec) ?: return@withContext null
            synchronized(cache) {
                if (cache.size >= MAX) cache.clear()
                cache[url] = bmp
            }
            bmp
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private val blurredCache = HashMap<String, Bitmap>()

    suspend fun loadBlurred(url: String, widthPx: Int = 180): Bitmap? = withContext(Dispatchers.IO) {
        synchronized(blurredCache) { blurredCache[url] }?.let { return@withContext it }
        val src = load(url, widthPx) ?: return@withContext null
        val tinyW = 24
        val tinyH = ((src.height.toFloat() / src.width.coerceAtLeast(1)) * tinyW).toInt().coerceIn(14, 32)
        val tiny = Bitmap.createScaledBitmap(src, tinyW, tinyH, true)
        val soft = Bitmap.createScaledBitmap(tiny, 96, (tinyH * 4).coerceAtLeast(56), true)
        if (tiny !== src && !tiny.isRecycled) tiny.recycle()
        synchronized(blurredCache) {
            if (blurredCache.size >= MAX) blurredCache.clear()
            blurredCache[url] = soft
        }
        soft
    }

    fun rounded(ctx: Context, bmp: Bitmap, radiusDp: Float) = RoundedBitmapDrawableFactory
        .create(ctx.resources, bmp).apply {
            cornerRadius = radiusDp * ctx.resources.displayMetrics.density
            isCircular = false
        }
}
