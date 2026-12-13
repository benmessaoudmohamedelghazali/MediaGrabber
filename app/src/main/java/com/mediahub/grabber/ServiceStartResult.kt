package com.mediahub.grabber

import android.view.View
import com.google.android.material.snackbar.Snackbar

sealed class ServiceStartResult {
    object Started : ServiceStartResult()
    object NotRequested : ServiceStartResult()
    data class Failed(val detail: String) : ServiceStartResult()
}

data class EnqueueResult(val job: Job, val serviceStart: ServiceStartResult)

object ServiceStartFeedback {
    fun show(
        anchor: View,
        result: ServiceStartResult,
        retry: () -> ServiceStartResult,
        onRetryStarted: () -> Unit = {}
    ) {
        if (result !is ServiceStartResult.Failed) return
        Snackbar.make(anchor, R.string.service_start_failed, Snackbar.LENGTH_INDEFINITE)
            .setAction(R.string.action_retry) {
                when (val retryResult = retry()) {
                    ServiceStartResult.Started -> onRetryStarted()
                    is ServiceStartResult.Failed -> show(anchor, retryResult, retry, onRetryStarted)
                    ServiceStartResult.NotRequested -> Unit
                }
            }
            .show()
    }
}
