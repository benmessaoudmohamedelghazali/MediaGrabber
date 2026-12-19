package com.mediahub.grabber.engine.coordinator

import com.mediahub.grabber.JobStatus

/**
 * Typed recovery descriptor for a job that was interrupted by a crash
 * or process death. Replaces the ad-hoc "status == RUNNING on startup"
 * check with a structured recovery plan.
 *
 * PR 4: Each recovery case maps to a concrete action the coordinator
 * can take instead of a blanket reset.
 */
data class RecoveryDescriptor(
    val jobId: String,
    val reason: Reason,
    val action: Action
) {
    enum class Reason {
        /** Process was killed (OOM, user swipe, system reclamation). */
        PROCESS_DEATH,
        /** Service was stopped mid-download (battery saver, manual stop). */
        SERVICE_STOP,
        /** Device rebooted while downloads were active. */
        DEVICE_REBOOT,
        /** Job was in RUNNING state on fresh load with no matching process. */
        STALE_STATE
    }

    enum class Action {
        /** Re-queue the job from scratch. */
        REQUEUE,
        /** Resume from where it left off (aria2 .part files intact). */
        RESUME_PARTIAL,
        /** Mark as failed — unrecoverable (e.g. URL expired). */
        FAIL,
        /** Skip — job is already in a terminal state. */
        SKIP
    }

    companion object {
        /**
         * Classify a stale job into a recovery descriptor.
         * Currently all stale RUNNING jobs get REQUEUE; future versions
         * can inspect partial files to decide RESUME_PARTIAL.
         */
        fun classify(jobId: String, status: JobStatus, bytesSoFar: Long): RecoveryDescriptor {
            return if (status == JobStatus.RUNNING) {
                RecoveryDescriptor(
                    jobId = jobId,
                    reason = Reason.STALE_STATE,
                    action = if (bytesSoFar > 0) Action.RESUME_PARTIAL else Action.REQUEUE
                )
            } else {
                RecoveryDescriptor(jobId, Reason.STALE_STATE, Action.SKIP)
            }
        }
    }
}
