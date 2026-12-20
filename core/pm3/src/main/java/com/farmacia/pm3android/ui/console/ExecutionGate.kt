// Serialized execution gate for native Proxmark3 and Python work.
// Keeps the mutex as the single source of truth so a grace-timed UI unblock
// after a wedged native call can never allow a second native command to overlap.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.ui.console

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

internal class ExecutionGate(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val abortGraceMs: Long = DEFAULT_ABORT_GRACE_MS,
    private val onResetStop: () -> Unit = {},
    private val onStartForeground: () -> Unit = {},
    private val onStopForeground: () -> Unit = {},
    private val onStuck: () -> Unit = {},
) {
    private val execMutex = Mutex()
    private val busyFlow = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = busyFlow

    private var execJob: Job? = null
    private var abortGraceJob: Job? = null

    fun submit(
        foreground: Boolean = false,
        block: suspend () -> Unit,
    ): Boolean {
        if (!execMutex.tryLock()) {
            if (!busyFlow.value) {
                onStuck()
            }
            return false
        }
        abortGraceJob?.cancel()
        abortGraceJob = null
        busyFlow.value = true
        onResetStop()
        if (foreground) {
            runCatching { onStartForeground() }
        }
        execJob = scope.launch {
            try {
                block()
            } finally {
                abortGraceJob?.cancel()
                abortGraceJob = null
                busyFlow.value = false
                execMutex.unlock()
                if (foreground) {
                    runCatching { onStopForeground() }
                }
            }
        }
        return true
    }

    /**
     * Aborts the native call after a link loss and, when it does not return
     * within [abortGraceMs], re-enables the UI while keeping the mutex held.
     */
    fun abortExecution(abortNative: suspend () -> Unit) {
        val currentExec = execJob
        scope.launch(ioDispatcher) { runCatching { abortNative() } }
        abortGraceJob?.cancel()
        abortGraceJob = scope.launch {
            delay(abortGraceMs)
            if (busyFlow.value && execJob === currentExec) {
                busyFlow.value = false
                onStuck()
            }
        }
    }

    /** Cancels an in-flight connect job and invokes [cancelTransport] off Main. */
    fun cancelActive(cancelTransport: suspend () -> Unit) {
        execJob?.cancel()
        scope.launch(ioDispatcher) {
            runCatching { cancelTransport() }
        }
    }

    companion object {
        const val DEFAULT_ABORT_GRACE_MS = 1_500L
    }
}
