package com.mediahub.grabber.engine

import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.mediahub.grabber.R
import java.io.File

class AppUpdateUi(
    private val activity: AppCompatActivity,
    private val viewModel: AppUpdateViewModel
) {
    private var progressDialog: AlertDialog? = null
    private var failureDialog: AlertDialog? = null

    fun render(state: AppUpdateState) {
        if (activity.isFinishing || activity.isDestroyed) return
        when (state) {
            AppUpdateState.Idle -> dismissProgress()
            is AppUpdateState.Downloading -> showProgress(state)
            is AppUpdateState.ReadyToInstall -> install(state.file)
            is AppUpdateState.Failed -> showFailure(state)
        }
    }

    private fun showProgress(state: AppUpdateState.Downloading) {
        val message = activity.getString(R.string.app_update_progress, state.percent)
        val current = progressDialog
        if (current?.isShowing == true) {
            current.setMessage(message)
            return
        }
        progressDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.app_update_downloading, state.release.version))
            .setMessage(message)
            .setCancelable(false)
            .setNegativeButton(android.R.string.cancel) { _, _ -> viewModel.cancelDownload() }
            .show()
    }

    private fun install(file: File) {
        dismissProgress()
        if (!viewModel.claimInstallerHandoff(file)) return
        if (AppUpdater.install(activity, file)) {
            viewModel.installerLaunched(file)
        } else {
            viewModel.installerFailed(file)
            render(viewModel.state.value)
        }
    }

    private fun showFailure(state: AppUpdateState.Failed) {
        dismissProgress()
        if (failureDialog?.isShowing == true) return
        failureDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.app_update_failed_title)
            .setMessage(activity.getString(R.string.app_update_failed_message, state.detail))
            .setPositiveButton(R.string.app_update_retry) { _, _ ->
                viewModel.consumeFailure()
                viewModel.download(activity.applicationContext, state.release)
            }
            .setNeutralButton(R.string.app_update_release_page) { _, _ ->
                viewModel.consumeFailure()
                AppUpdater.openReleasePage(activity, state.release.htmlUrl)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> viewModel.consumeFailure() }
            .show()
    }

    private fun dismissProgress() {
        progressDialog?.dismiss()
        progressDialog = null
    }
}
