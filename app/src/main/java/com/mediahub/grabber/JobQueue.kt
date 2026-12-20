package com.mediahub.grabber

import android.content.Context
import android.util.AtomicFile
import com.mediahub.grabber.data.downloads.DownloadQueueRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

object JobQueue : DownloadQueueRepository {

    private val _jobs = MutableStateFlow<List<Job>>(emptyList())
    override val jobs: StateFlow<List<Job>> = _jobs

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var appContext: Context? = null

    // Structural transitions are atomic and durable before returning. Progress ticks stay memory-only.
    private fun persistTransition() {
        appContext?.let { ctx ->
            _jobs.value = JobPersistence.retained(_jobs.value, Prefs.keepHistory(ctx))
            save(ctx)
        }
    }

    @Synchronized override fun set(list: List<Job>) { _jobs.value = list; persistTransition() }

    @Synchronized override fun add(job: Job) { addAll(listOf(job)) }

    /** Append an imported batch with one state emission and one atomic persistence write. */
    @Synchronized override fun addAll(jobs: List<Job>) {
        if (jobs.isEmpty()) return
        _jobs.value = _jobs.value + jobs
        persistTransition()
    }

    @Synchronized override fun update(id: String, block: (Job) -> Job) {
        _jobs.value = _jobs.value.map { if (it.id == id) block(it) else it }
        persistTransition()
    }

    /**
     * Claims the next queued job in original playlist/creation order so
     * playlists always download and save in their exact source order.
     */
    override fun nextQueued(): Job? = _jobs.value
        .filter { it.status == JobStatus.QUEUED }
        .minWithOrNull(compareBy<Job> { if (it.playlistIndex > 0) it.playlistIndex else Int.MAX_VALUE }.thenBy { it.createdAt })

    override fun queued(): List<Job> = _jobs.value.filter { it.status == JobStatus.QUEUED }

    override fun running(): List<Job> = _jobs.value.filter { it.status == JobStatus.RUNNING }

    override fun paused(): List<Job> = _jobs.value.filter { it.status == JobStatus.PAUSED }

    @Synchronized
    override fun claimNext(parallel: Int): Job? {
        if (running().size >= parallel) return null
        val next = nextQueued() ?: return null
        _jobs.value = _jobs.value.map {
            if (it.id == next.id) it.copy(status = JobStatus.RUNNING) else it
        }
        persistTransition()
        return next
    }

    @Synchronized override fun updateProgress(id: String, progress: Float, eta: String, speed: String) {
        _jobs.value = _jobs.value.map {
            if (it.id != id || it.status != JobStatus.RUNNING) it else it.copy(
                progress = if (progress >= 0f) progress else it.progress,
                eta = eta,
                speed = speed,
                status = JobStatus.RUNNING
            )
        }
    }

    @Synchronized override fun resetStale() {
        _jobs.value = _jobs.value.map {
            if (it.status == JobStatus.RUNNING) it.copy(status = JobStatus.QUEUED) else it
        }
    }

    @Synchronized override fun retry(ids: Set<String>) {
        _jobs.value = QueueActions.apply(_jobs.value, ids, QueueAction.RETRY, System.currentTimeMillis())
        persistTransition()
    }

    @Synchronized override fun removeHistory(id: String) {
        _jobs.value = _jobs.value.filterNot { it.id == id && it.isFinished }
        persistTransition()
    }

    @Synchronized override fun clearFinished() {
        appContext?.let { MediaCatalog.backfill(it, _jobs.value) }
        _jobs.value = _jobs.value.filter { !it.isFinished }
        persistTransition()
    }

    override fun saveAsync(ctx: Context) {
        val appCtx = ctx.applicationContext
        ioScope.launch { save(appCtx) }
    }

    @Synchronized override fun save(ctx: Context) {
        // Save to legacy JSON for backward compatibility during migration
        runCatching {
            val text = JobPersistence.encode(JobPersistence.retained(_jobs.value, Prefs.keepHistory(ctx)))
            val target = AtomicFile(File(ctx.filesDir, "history.json"))
            val stream = target.startWrite()
            try {
                stream.write(text.toByteArray(Charsets.UTF_8))
                target.finishWrite(stream)
            } catch (e: Exception) {
                target.failWrite(stream)
                throw e
            }
        }.onFailure { Diag.add("queue", "Could not save history: ${it.javaClass.simpleName}") }

    }

    private var loaded = false

    @Synchronized override fun load(ctx: Context) {
        if (loaded) return
        appContext = ctx.applicationContext

        loaded = true
        
        // Load from legacy JSON first (for backward compatibility)
        runCatching {
            val f = File(ctx.filesDir, "history.json")
            if (!f.exists() && !File(f.path + ".bak").exists()) return@runCatching
            val restored = JobPersistence.retained(JobPersistence.decode(
                AtomicFile(f).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            ), Prefs.keepHistory(ctx))
            if (restored.isNotEmpty()) _jobs.value = restored
        }.onFailure {
            Diag.add("queue", "Could not restore history: ${it.javaClass.simpleName}")
            // Preserve damaged input for recovery instead of overwriting the only copy.
            runCatching {
                val file = File(ctx.filesDir, "history.json")
                if (file.isFile) file.copyTo(File(ctx.filesDir, "history-recovery-${System.currentTimeMillis()}.json"))
            }
        }

    }
}
