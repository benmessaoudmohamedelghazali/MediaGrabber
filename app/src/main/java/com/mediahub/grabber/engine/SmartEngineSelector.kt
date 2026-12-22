package com.mediahub.grabber.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.mediahub.grabber.Diag
import com.mediahub.grabber.DownloadRecovery
import com.mediahub.grabber.Job
import com.mediahub.grabber.Prefs
import com.mediahub.grabber.SpeedTest
import com.mediahub.grabber.Ytdlp

/**
 * Intelligent download-strategy selector.
 *
 * Inspects URL/host characteristics, manifest/post-processing flags, network type (Wi-Fi vs
 * cellular), and recent host 403/aria2 failures to pick the fastest reliable engine and safe
 * concurrency ceiling without triggering CDN 403 rate-limits.
 */
object SmartEngineSelector {

    enum class Strategy { DIRECT_ARIA2, ARIA2, BUILTIN }

    data class Decision(
        val strategy: Strategy,
        val connections: Int,
        val reason: String
    )

    private val rateLimitedHosts = setOf(
        "youtube.com", "youtu.be", "googlevideo.com",
        "tiktok.com", "instagram.com", "x.com", "twitter.com", "facebook.com", "fb.watch"
    )

    fun decide(
        ctx: Context,
        job: Job,
        forceBuiltin: Boolean,
        activeParallel: Int,
        hasDirectCandidate: Boolean
    ): Decision {
        val host = DownloadRecovery.hostOf(job.url)
        val unmetered = isUnmetered(ctx)
        val isRateLimitedHost = rateLimitedHosts.any { host == it || host.endsWith(".$it") }
        val isYouTube = com.mediahub.grabber.ExtractionPolicy.isYouTubeUrl(job.url)
        val mode = Prefs.engineMode(ctx)

        if (!isYouTube && (forceBuiltin || DownloadRecovery.prefersBuiltinHost(job.url))) {
            val frags = if (isRateLimitedHost) 2 else if (unmetered) (16 / activeParallel).coerceIn(4, 16) else 4
            return Decision(Strategy.BUILTIN, frags, "host-recovery-or-forced")
        }

        if (mode == "native" || (mode == "auto" && SpeedTest.chosen(ctx) == SpeedTest.Engine.NATIVE)) {
            val frags = if (isRateLimitedHost) 2 else if (unmetered) (16 / activeParallel).coerceIn(4, 16) else 4
            return Decision(Strategy.BUILTIN, frags, "user-or-benchmark-native")
        }

        val needsYtdlpPipeline = job.playlist ||
            job.clipRange.isNotBlank() ||
            job.url.contains(".m3u8", ignoreCase = true) ||
            job.url.contains(".mpd", ignoreCase = true) ||
            Prefs.embedSubs(ctx) ||
            Prefs.embedThumbnail(ctx) ||
            Prefs.sponsorBlock(ctx)

        if (needsYtdlpPipeline || !Ytdlp.ariaReady) {
            val frags = if (isRateLimitedHost) 2 else if (unmetered) 8 else 4
            return Decision(Strategy.BUILTIN, frags, if (!Ytdlp.ariaReady) "aria2-unavailable" else "manifest-or-postprocess")
        }

        val safeConn = when {
            isRateLimitedHost && unmetered -> 4
            isRateLimitedHost -> 2
            unmetered -> (16 / activeParallel).coerceIn(4, 16)
            else -> 4
        }

        if (hasDirectCandidate && (job.audioFormat != "mp3" || Ytdlp.ffmpegReady)) {
            return Decision(Strategy.DIRECT_ARIA2, safeConn, "direct-stream-fastpath")
        }

        return Decision(Strategy.ARIA2, safeConn, if (isRateLimitedHost) "throttled-host-aria2" else "aria2-turbo")
    }

    private fun isUnmetered(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(net) ?: return true
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun log(job: Job, d: Decision) {
        Diag.add("smart-engine", "job ${job.id.take(8)} -> ${d.strategy} (conn=${d.connections}, ${d.reason})")
    }
}
