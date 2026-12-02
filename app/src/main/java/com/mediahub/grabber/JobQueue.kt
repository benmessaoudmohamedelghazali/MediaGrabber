package com.mediahub.grabber

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object JobQueue {

    private val _jobs = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = _jobs

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Synchronized fun set(list: List<Job>) { _jobs.value = list }

    @Synchronized fun add(job: Job) { _jobs.value = _jobs.value + job }

    @Synchronized fun update(id: String, block: (Job) -> Job) {
        _jobs.value = _jobs.value.map { if (it.id == id) block(it) else it }
    }

    /**
     * Claims the next queued job in original playlist/creation order so
     * playlists always download and save in their exact source order.
     */
    fun nextQueued(): Job? = _jobs.value
        .filter { it.status == JobStatus.QUEUED }
        .minWithOrNull(compareBy<Job> { if (it.playlistIndex > 0) it.playlistIndex else Int.MAX_VALUE }.thenBy { it.createdAt })

    fun queued(): List<Job> = _jobs.value.filter { it.status == JobStatus.QUEUED }

    fun running(): List<Job> = _jobs.value.filter { it.status == JobStatus.RUNNING }

    fun paused(): List<Job> = _jobs.value.filter { it.status == JobStatus.PAUSED }

    @Synchronized
    fun claimNext(parallel: Int): Job? {
        if (running().size >= parallel) return null
        val next = nextQueued() ?: return null
        _jobs.value = _jobs.value.map {
            if (it.id == next.id) it.copy(status = JobStatus.RUNNING) else it
        }
        return next
    }

    @Synchronized fun updateProgress(id: String, progress: Float, eta: String, speed: String) {
        _jobs.value = _jobs.value.map {
            if (it.id != id || it.status != JobStatus.RUNNING) it else it.copy(
                progress = if (progress >= 0f) progress else it.progress,
                eta = eta,
                speed = speed,
                status = JobStatus.RUNNING
            )
        }
    }

    @Synchronized fun resetStale() {
        _jobs.value = _jobs.value.map {
            if (it.status == JobStatus.RUNNING) it.copy(status = JobStatus.QUEUED) else it
        }
    }

    @Synchronized fun clearFinished() {
        _jobs.value = _jobs.value.filter { !it.isFinished }
    }

    fun saveAsync(ctx: Context) {
        val appCtx = ctx.applicationContext
        ioScope.launch { save(appCtx) }
    }

    @Synchronized fun save(ctx: Context) {
        runCatching {
            val arr = JSONArray()
            _jobs.value.filter { it.isFinished || it.status == JobStatus.PAUSED }.sortedBy { it.finishedAt }.takeLast(200).forEach { j ->
                arr.put(JSONObject().apply {
                    put("id", j.id); put("url", j.url); put("title", j.title)
                    put("uploader", j.uploader); put("kind", j.kind.name)
                    put("quality", j.qualityLabel); put("selector", j.selector)
                    put("audioFormat", j.audioFormat ?: "")
                    put("status", j.status.name); put("file", j.filePath ?: "")
                    put("uri", j.mediaUri ?: ""); put("error", j.error ?: "")
                    put("createdAt", j.createdAt); put("finishedAt", j.finishedAt)
                    put("bytes", j.bytes)
                    put("displayName", j.displayName)
                    put("fav", j.favorite)
                    put("pidx", j.playlistIndex)
                    put("clip", j.clipRange)
                })
            }
            val target = AtomicFile(File(ctx.filesDir, "history.json"))
            val stream = target.startWrite()
            try {
                stream.write(arr.toString().toByteArray(Charsets.UTF_8))
                target.finishWrite(stream)
            } catch (e: Exception) {
                target.failWrite(stream)
                throw e
            }
        }
    }

    private var loaded = false

    @Synchronized fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val f = File(ctx.filesDir, "history.json")
            if (!f.exists()) return
            val arr = JSONArray(AtomicFile(f).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
            val restored = ArrayList<Job>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                restored += Job(
                    id = o.optString("id", "h$i"),
                    url = o.optString("url"),
                    title = o.optString("title"),
                    uploader = o.optString("uploader"),
                    thumbnail = null,
                    kind = runCatching { Kind.valueOf(o.optString("kind", "VIDEO")) }.getOrDefault(Kind.VIDEO),
                    qualityLabel = o.optString("quality"),
                    selector = o.optString("selector"),
                    audioFormat = o.optString("audioFormat").ifEmpty { null },
                    status = runCatching { JobStatus.valueOf(o.optString("status", "DONE")) }.getOrDefault(JobStatus.DONE),
                    filePath = o.optString("file").ifEmpty { null },
                    mediaUri = o.optString("uri").ifEmpty { null },
                    error = o.optString("error").ifEmpty { null },
                    createdAt = o.optLong("createdAt"),
                    finishedAt = o.optLong("finishedAt"),
                    bytes = o.optLong("bytes"),
                    displayName = o.optString("displayName"),
                    favorite = o.optBoolean("fav", false),
                    playlistIndex = o.optInt("pidx", 0),
                    clipRange = o.optString("clip")
                )
            }
            if (restored.isNotEmpty()) _jobs.value = restored
        }
    }
}
