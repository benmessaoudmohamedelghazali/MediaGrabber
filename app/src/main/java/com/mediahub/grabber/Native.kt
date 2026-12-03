package com.mediahub.grabber

import org.json.JSONObject

/**
 * JNI bridge into the Rust core (`grabber_core`).
 *
 * Kotlin asks Rust for a download plan: the exact `-f` selector plus every
 * yt-dlp / aria2c flag. If the native lib is absent, a pure-Kotlin fallback
 * mirrors the exact same tuned rules.
 */
object Native {

    private val loaded: Boolean by lazy {
        runCatching { System.loadLibrary("grabber_core") }.isSuccess
    }

    external fun plan(json: String): String
    external fun coreVersion(): String
    external fun parseBatchFile(content: String, fileName: String): String

    data class Plan(
        val selector: String,
        val args: List<Pair<String, String>>,
        val notes: List<String>,
        val merge: Boolean,
        val workerThreads: Int,
        val native: Boolean
    )

    fun isNative() = loaded

    fun version(): String = if (loaded) runCatching { coreVersion() }.getOrDefault("n/a") else "n/a"

    /**
     * Normalizes aria2c downloader args so both freshly built and prebuilt
     * native libraries benefit from clean flag spacing and 1M min-split-size.
     */
    fun normalizeAriaArgs(raw: String): String {
        if (!raw.startsWith("aria2c:")) return raw
        return raw
            .replace("--async-dns=true", "--async-dns=false")
            .replace("--max-tries=10", "--max-tries=10")
            .replace("--enable-http-pipelining=true--max-http-request-headers=0",
                "--enable-http-pipelining=true --http-accept-gzip=true --async-dns=false")
            .replace("--max-http-request-headers=0", "")
            .replace("-k 4M --min-split-size=4M", "-k 1M --min-split-size=1M --stream-piece-selector=geom --optimize-concurrent-downloads=true")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    /** Rust-planned argument list for listing a playlist (mode="list"). */
    fun buildListPlan(start: Int = 0, limit: Int = 0): Plan {
        val req = JSONObject().apply {
            put("mode", "list")
            put("start", start)
            put("limit", limit)
        }
        if (loaded) {
            runCatching {
                val out = JSONObject(plan(req.toString()))
                if (!out.has("error")) return Plan(
                    selector = "", args = parseArgs(out), notes = parseNotes(out),
                    merge = false, workerThreads = 1, native = true
                )
            }
        }
        val args = mutableListOf("--flat-playlist" to "", "--no-warnings" to "",
            "--no-cache-dir" to "", "--no-js-runtimes" to "",
            "--socket-timeout" to "8", "--retries" to "1")
        if (limit > 0) {
            val first = start.coerceAtLeast(1).toLong()
            args += "--playlist-items" to "$first-${first + limit.toLong() - 1}"
        }
        args += "--print" to "%(.{id,url,title,duration,thumbnails,playlist_index})j"
        return Plan("", args, listOf("kotlin fallback list plan"), false, 1, false)
    }

    /** Rust-planned argument list for a metadata-only read (mode="info"). */
    fun buildInfoPlan(playlist: Boolean, allowJs: Boolean = false): Plan {
        val req = JSONObject().apply {
            put("mode", "info")
            put("playlist", playlist)
            put("allow_js", allowJs)
        }
        if (loaded) {
            runCatching {
                val out = JSONObject(plan(req.toString()))
                if (!out.has("error")) return Plan(
                    selector = out.optString("selector"),
                    args = parseArgs(out),
                    notes = parseNotes(out),
                    merge = false,
                    workerThreads = 1,
                    native = true
                )
            }
        }
        val args = mutableListOf(
            "--print" to "%(.{id,title,uploader,channel,duration,thumbnail,extractor,is_live,playlist_title,playlist_count,playlist_index})j",
            "--print" to "%(formats.:.{format_id,ext,height,fps,vcodec,acodec,abr,tbr,filesize,filesize_approx,format_note})j",
            "--no-mtime" to "", "--no-write-thumbnail" to "",
            "--no-check-formats" to "", "--socket-timeout" to "6",
            "--retries" to "0", "--no-cache-dir" to "", "--no-warnings" to ""
        )
        if (!allowJs) args += "--no-js-runtimes" to ""
        if (playlist) args += "--playlist-items" to "1" else args += "--no-playlist" to ""
        return Plan("", args, listOf("kotlin fallback info plan"), false, 1, false)
    }

    private fun parseArgs(out: JSONObject): List<Pair<String, String>> {
        val args = ArrayList<Pair<String, String>>()
        val arr = out.optJSONArray("args") ?: return args
        for (i in 0 until arr.length()) {
            val pair = arr.getJSONArray(i)
            val k = pair.getString(0)
            val v = if (pair.length() > 1) pair.getString(1) else ""
            args += k to (if (k == "--downloader-args") normalizeAriaArgs(v) else v)
        }
        return args
    }

    private fun parseNotes(out: JSONObject): List<String> {
        val notes = ArrayList<String>()
        val n = out.optJSONArray("notes") ?: return notes
        for (i in 0 until n.length()) notes += n.getString(i)
        return notes
    }

    fun buildPlan(
        kind: Kind,
        formatId: String,
        height: Int,
        progressive: Boolean,
        playlist: Boolean,
        audioFormat: String?,
        ffmpeg: Boolean,
        aria2: Boolean,
        jsRuntime: String = "",
        frags: Int = 32,
        parallel: Int = 1,
        selectorOverride: String = "",
        aria2Path: String = "",
        concurrentDownloads: Int = 0,
        limitRate: Long = 0,
        avoidThrottling: Boolean = true
    ): Plan {
        val req = JSONObject().apply {
            put("kind", if (kind == Kind.AUDIO) "audio" else "video")
            put("format_id", formatId)
            put("height", height)
            put("progressive", progressive)
            put("playlist", playlist)
            put("audio_format", audioFormat ?: "")
            put("ffmpeg", ffmpeg)
            put("aria2", aria2)
            put("js_runtime", jsRuntime)
            put("concurrent_fragments", frags)
            put("parallel", parallel)
            if (selectorOverride.isNotEmpty()) put("selector_override", selectorOverride)
            if (aria2Path.isNotEmpty()) put("aria2_path", aria2Path)
            if (concurrentDownloads > 0) put("concurrent_downloads", concurrentDownloads)
            if (limitRate > 0) put("limit_rate", limitRate)
            put("avoid_throttling", avoidThrottling)
        }
        if (loaded) {
            runCatching {
                val out = JSONObject(plan(req.toString()))
                if (!out.has("error")) {
                    return Plan(
                        selector = out.optString("selector"),
                        args = parseArgs(out),
                        notes = parseNotes(out),
                        merge = out.optBoolean("merge"),
                        workerThreads = out.optInt("worker_threads", 8),
                        native = true
                    )
                }
            }
        }
        // ---- Kotlin fallback (identical tuned rules) ----
        val maxHeight = if (height > 0) height else 99999
        val sel = when {
            kind == Kind.AUDIO && formatId.isEmpty() -> "bestaudio/best"
            kind == Kind.AUDIO -> "$formatId/bestaudio"
            formatId.isEmpty() -> "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best"
            progressive -> "$formatId/best"
            playlist -> "bestvideo[height<=$maxHeight][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=$maxHeight]+bestaudio/best[height<=$maxHeight]/best"
            else -> "$formatId+bestaudio[ext=m4a]/$formatId+bestaudio"
        }
        val args = ArrayList<Pair<String, String>>()
        fun add(k: String, v: String = "") { args += k to v }
        add("--no-update"); add("--retries", "10"); add("--fragment-retries", "10")
        add("--retry-sleep", "1"); add("--socket-timeout", "10")
        add("--continue"); add("--no-overwrites"); add("--no-warnings"); add("--newline")
        if (playlist) add("--yes-playlist") else add("--no-playlist")
        val conn = if (parallel > 1) (40 / parallel).coerceIn(4, 16) else 16
        if (aria2 && aria2Path.isNotEmpty()) {
            add("--downloader", aria2Path)
            add(
                "--downloader-args",
                "aria2c:-x $conn -s $conn -k 1M --min-split-size=1M " +
                    "--max-connection-per-server=$conn --split=$conn " +
                    "--stream-piece-selector=geom --optimize-concurrent-downloads=true " +
                    "--file-allocation=none --allow-overwrite=true --auto-file-renaming=false " +
                    "--max-tries=10 --retry-wait=1 --console-log-level=warn --summary-interval=1 " +
                    "--connect-timeout=10 --timeout=10 --lowest-speed-limit=1 --enable-http-pipelining=true " +
                    "--http-accept-gzip=true --async-dns=false --disk-cache=32M"
            )
            add("--max-downloads", parallel.coerceAtLeast(1).toString())
        } else {
            val tunedFrags = if (parallel > 1) (frags / parallel).coerceIn(6, frags) else frags
            add("-N", tunedFrags.toString())
            add("--concurrent-fragments", tunedFrags.toString())
        }
        if (limitRate > 0) add("--limit-rate", limitRate.toString())
        if (avoidThrottling) add("--extractor-args", "youtube:formats=missing_pot")
        val sel2 = if (selectorOverride.isNotEmpty()) selectorOverride else sel
        if (kind == Kind.AUDIO) {
            add("--add-metadata")
            if (ffmpeg) {
                if (audioFormat.equals("mp3", ignoreCase = true)) {
                    add("-x"); add("--audio-format", "mp3"); add("--audio-quality", "0")
                } else add("--audio-format", "best")
            }
        }
        return Plan(sel2, args, listOf("kotlin fallback plan (turbo)"),
            merge = kind == Kind.VIDEO && ffmpeg, workerThreads = frags, native = false)
    }
}
