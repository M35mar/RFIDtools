// In-app update check, download, and APK install controller extracted from Pm3ViewModel.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.ui.console

import android.app.Application
import com.farmacia.pm3android.BuildConfig
import com.farmacia.pm3android.R
import com.farmacia.pm3android.data.AppPreferences
import com.farmacia.pm3android.update.ApkInstaller
import com.farmacia.pm3android.update.ReleaseCheck
import com.farmacia.pm3android.update.ReleaseInfo
import com.farmacia.pm3android.update.UpdateManager
import com.farmacia.pm3android.update.UpdateState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal class UpdateController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val preferences: AppPreferences,
    private val updateManager: UpdateManager,
    private val notify: (String) -> Unit,
) {
    private val updateStateFlow = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = updateStateFlow

    private val updatePromptFlow = MutableStateFlow<ReleaseInfo?>(null)
    val updatePrompt: StateFlow<ReleaseInfo?> = updatePromptFlow

    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null

    fun checkForUpdates(manual: Boolean) {
        val current = updateStateFlow.value
        if (current is UpdateState.Checking || current is UpdateState.Downloading) return
        updateCheckJob?.cancel()
        updateStateFlow.value = UpdateState.Checking
        updateCheckJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                when (val result = updateManager.check(
                    BuildConfig.VERSION_NAME,
                    BuildConfig.APPLICATION_ID,
                )) {
                    is ReleaseCheck.Newer -> {
                        updateStateFlow.value = UpdateState.Available(result.release)
                        if (!manual &&
                            preferences.lastNotifiedUpdateVersion() != result.release.versionName
                        ) {
                            updatePromptFlow.value = result.release
                        }
                    }

                    is ReleaseCheck.Current ->
                        updateStateFlow.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME)

                    is ReleaseCheck.Incompatible -> {
                        updateStateFlow.value = if (manual) {
                            UpdateState.Error(
                                app.getString(
                                    R.string.update_no_asset,
                                    result.release.versionName,
                                ),
                            )
                        } else {
                            UpdateState.Idle
                        }
                    }
                }
            } catch (t: CancellationException) {
                if (updateCheckJob === self && updateStateFlow.value is UpdateState.Checking) {
                    updateStateFlow.value = UpdateState.Idle
                }
                throw t
            } catch (t: Throwable) {
                if (manual) {
                    updateStateFlow.value = UpdateState.Error(errorText(t))
                } else {
                    updateStateFlow.value = UpdateState.Idle
                }
            }
        }
    }

    fun dismissUpdatePrompt() {
        updatePromptFlow.value?.let { preferences.markUpdateNotified(it.versionName) }
        updatePromptFlow.value = null
    }

    fun downloadUpdate() {
        val available = updateStateFlow.value as? UpdateState.Available ?: return
        val asset = available.release.asset ?: return
        if (updateStateFlow.value is UpdateState.Downloading) return
        updateCheckJob?.cancel()
        updateDownloadJob?.cancel()
        updateStateFlow.value = UpdateState.Downloading(
            release = available.release,
            bytesRead = 0L,
            totalBytes = asset.sizeBytes,
        )
        notify(app.getString(R.string.update_download_started))
        updateDownloadJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                val file = updateManager.download(asset) { read, total ->
                    updateStateFlow.value = UpdateState.Downloading(
                        release = available.release,
                        bytesRead = read,
                        totalBytes = total,
                    )
                }
                updateStateFlow.value = UpdateState.Ready(available.release, file)
                installUpdate()
            } catch (t: CancellationException) {
                if (updateDownloadJob === self && updateStateFlow.value is UpdateState.Downloading) {
                    updateStateFlow.value = UpdateState.Available(available.release)
                }
                throw t
            } catch (t: Throwable) {
                updateStateFlow.value = UpdateState.Error(errorText(t))
                notify(app.getString(R.string.update_download_failed, errorText(t)))
            }
        }
    }

    fun installUpdate() {
        val ready = updateStateFlow.value as? UpdateState.Ready ?: return
        ApkInstaller.check(app, ready.file)?.let { rejection ->
            val message = app.getString(
                when (rejection) {
                    ApkInstaller.Rejection.NOT_OUR_APP -> R.string.update_reject_package
                    ApkInstaller.Rejection.NOT_NEWER -> R.string.update_reject_older
                    ApkInstaller.Rejection.SIGNATURE_MISMATCH -> R.string.update_reject_signature
                },
            )
            ready.file.delete()
            updateStateFlow.value = UpdateState.Error(message)
            notify(message)
            return
        }
        if (!ApkInstaller.canInstall(app)) {
            updateStateFlow.value = ready.copy(needsPermission = true)
            notify(app.getString(R.string.update_permission_message))
            ApkInstaller.openInstallPermission(app)
            return
        }
        if (!ApkInstaller.install(app, ready.file)) {
            updateStateFlow.value = ready.copy(needsPermission = true)
            notify(app.getString(R.string.update_install_failed))
        }
    }

    private fun errorText(t: Throwable): String =
        t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
}
