package com.mediahub.grabber.engine.coordinator

import com.mediahub.grabber.data.downloads.DownloadRepositories

import android.content.Context
import com.mediahub.grabber.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Coordinates the full download lifecycle for all jobs.
 *
 * PR 4: Extracts orchestration logic from [DownloadService] into a
 * testable, process-isolated coordinator. The service remains the
 * Android integration point (foreground notifications, lifecycle),
 * but delegates all download decisions here.
 *
 * Recovery: on service restart, [rehydrate] inspects running jobs and
 * resets them to QUEUED so the coordinator can retry them.
 */
class DownloadCoordinator(
    private val gateway: ProcessGateway,
    private val context: Context
) {

    private val _state = MutableStateFlow(CoordinatorState.IDLE)
    val state: StateFlow<CoordinatorState> = _state

    enum class CoordinatorState { IDLE, DRAINING, STOPPING }

    /**
     * Recovery on service (re)start: any job that was RUNNING when the
     * process died gets reset to QUEUED so it can be retried cleanly.
     */
    fun rehydrate() {
        DownloadRepositories.queue.resetStale()
        Diag.add("coordinator", "rehydrated ${DownloadRepositories.queue.queued().size} queued jobs")
    }

    /** Whether the coordinator is actively draining the queue. */
    val isDraining: Boolean get() = _state.value == CoordinatorState.DRAINING

    fun beginDrain() { _state.value = CoordinatorState.DRAINING }
    fun endDrain() { _state.value = CoordinatorState.IDLE }

    /** Cancel a single job: stop its process and mark CANCELED. */
    fun cancel(jobId: String) {
        gateway.stop(jobId)
        DownloadRepositories.queue.update(jobId) {
            if (it.status == JobStatus.QUEUED || it.status == JobStatus.RUNNING || it.status == JobStatus.PAUSED)
                it.copy(status = JobStatus.CANCELED, eta = "", speed = "", finishedAt = System.currentTimeMillis())
            else it
        }
    }

    /** Pause a single job: stop its process and mark PAUSED. */
    fun pause(jobId: String) {
        gateway.stop(jobId)
        DownloadRepositories.queue.update(jobId) {
            if (it.status == JobStatus.QUEUED || it.status == JobStatus.RUNNING)
                it.copy(status = JobStatus.PAUSED, eta = "", speed = "Paused")
            else it
        }
    }

    /** Resume a paused job: mark it QUEUED so the scheduler picks it up. */
    fun resume(jobId: String) {
        DownloadRepositories.queue.update(jobId) {
            if (it.status == JobStatus.PAUSED)
                it.copy(status = JobStatus.QUEUED, speed = "", eta = "")
            else it
        }
    }

    /** Retry failed jobs: clear extraction snapshots and re-queue. */
    fun retry(jobIds: Set<String>) {
        DownloadRepositories.queue.jobs.value.filter { it.id in jobIds && it.status == JobStatus.FAILED }.forEach {
            ExtractionSnapshots.store.invalidate(it.url)
            com.mediahub.grabber.engine.DirectStreamCache.invalidate(it.url)
        }
        DownloadRepositories.queue.retry(jobIds)
    }

    /** Shut down all active processes. Called on service destroy. */
    fun shutdown() {
        _state.value = CoordinatorState.STOPPING
        gateway.stopAll()
        _state.value = CoordinatorState.IDLE
    }
}
