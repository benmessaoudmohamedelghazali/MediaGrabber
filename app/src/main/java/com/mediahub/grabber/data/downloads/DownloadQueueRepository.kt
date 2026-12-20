package com.mediahub.grabber.data.downloads

import android.content.Context
import com.mediahub.grabber.Job
import com.mediahub.grabber.JobQueue
import kotlinx.coroutines.flow.StateFlow

/**
 * Application-facing contract for durable queue state and scheduler transitions.
 * UI and service code depend on this interface through the app composition root;
 * the storage implementation can be replaced there without changing callers.
 */
interface DownloadQueueRepository {
    val jobs: StateFlow<List<Job>>

    fun set(list: List<Job>)
    fun add(job: Job)
    fun addAll(jobs: List<Job>)
    fun update(id: String, block: (Job) -> Job)
    fun nextQueued(): Job?
    fun queued(): List<Job>
    fun running(): List<Job>
    fun paused(): List<Job>
    fun claimNext(parallel: Int): Job?
    fun updateProgress(id: String, progress: Float, eta: String, speed: String)
    fun resetStale()
    fun retry(ids: Set<String>)
    fun removeHistory(id: String)
    fun clearFinished()
    fun saveAsync(ctx: Context)
    fun save(ctx: Context)
    fun load(ctx: Context)
}

/** Composition root for the currently app-scoped, durable queue implementation. */
object DownloadRepositories {
    val queue: DownloadQueueRepository = JobQueue
}
