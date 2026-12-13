package com.mediahub.grabber.engine

import android.content.Context
import androidx.lifecycle.ViewModel
import com.mediahub.grabber.DiagnosticRedaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

sealed class AppUpdateState {
    object Idle : AppUpdateState()
    data class Downloading(val release: AppUpdater.ReleaseInfo, val percent: Int) : AppUpdateState()
    data class ReadyToInstall(val release: AppUpdater.ReleaseInfo, val file: File) : AppUpdateState()
    data class Failed(val release: AppUpdater.ReleaseInfo, val detail: String) : AppUpdateState()
}

class AppUpdateViewModel : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = mutableState.asStateFlow()
    private var downloadJob: Job? = null
    private var pendingFile: File? = null
    private var installerHandoffFile: File? = null

    fun download(context: Context, release: AppUpdater.ReleaseInfo) {
        if (downloadJob?.isActive == true) return
        val appContext = context.applicationContext
        downloadJob = scope.launch {
            mutableState.value = AppUpdateState.Downloading(release, 0)
            try {
                val file = AppUpdater.downloadApk(appContext, release) { percent ->
                    mutableState.value = AppUpdateState.Downloading(release, percent)
                }
                pendingFile = file
                installerHandoffFile = null
                mutableState.value = AppUpdateState.ReadyToInstall(release, file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.value = AppUpdateState.Failed(
                    release,
                    DiagnosticRedaction.redact(e.message ?: e.javaClass.simpleName)
                )
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        pendingFile?.delete()
        pendingFile = null
        installerHandoffFile = null
        mutableState.value = AppUpdateState.Idle
    }

    fun claimInstallerHandoff(file: File): Boolean {
        val ready = mutableState.value as? AppUpdateState.ReadyToInstall ?: return false
        if (ready.file != file || installerHandoffFile == file) return false
        installerHandoffFile = file
        return true
    }

    fun installerLaunched(file: File) {
        if (pendingFile != file) return
        pendingFile = null
        installerHandoffFile = null
        mutableState.value = AppUpdateState.Idle
    }

    fun installerFailed(file: File) {
        val ready = mutableState.value as? AppUpdateState.ReadyToInstall ?: return
        if (ready.file == file) {
            installerHandoffFile = null
            mutableState.value = AppUpdateState.Failed(
                ready.release,
                "Could not open the Android package installer"
            )
        }
    }

    fun consumeFailure() {
        if (mutableState.value is AppUpdateState.Failed) {
            mutableState.value = AppUpdateState.Idle
        }
    }

    override fun onCleared() {
        scope.cancel()
        pendingFile?.delete()
        pendingFile = null
        installerHandoffFile = null
        super.onCleared()
    }
}
