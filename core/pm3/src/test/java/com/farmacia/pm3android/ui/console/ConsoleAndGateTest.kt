// Unit tests for ExecutionGate and ConsoleController extracted from Pm3ViewModel.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.ui.console

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConsoleAndGateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun executionGateSerializesWorkAndRejectsOverlap() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var resetCount = 0

        val gate = ExecutionGate(
            scope = this,
            ioDispatcher = Dispatchers.Unconfined,
            onResetStop = { resetCount++ },
        )

        val firstAccepted = gate.submit {
            started.complete(Unit)
            release.await()
        }
        assertTrue(firstAccepted)
        started.await()
        assertTrue(gate.busy.value)

        // Second submission while first is running must be rejected.
        val secondAccepted = gate.submit {}
        assertFalse(secondAccepted)
        assertEquals(1, resetCount)

        release.complete(Unit)
        // Wait for finally block to release mutex.
        while (gate.busy.value) {
            kotlinx.coroutines.yield()
        }
        assertFalse(gate.busy.value)
        assertTrue(gate.submit {})
    }

    @Test
    fun executionGateAbortGraceUnblocksUiWhileKeepingMutexHeld(): Unit = runBlocking {
        val release = CompletableDeferred<Unit>()
        var stuckNotifications = 0
        var abortedNative = false

        val gate = ExecutionGate(
            scope = this,
            ioDispatcher = Dispatchers.Unconfined,
            abortGraceMs = 40L,
            onStuck = { stuckNotifications++ },
        )

        assertTrue(gate.submit { release.await() })
        gate.abortExecution { abortedNative = true }

        // Wait past abortGraceMs while the job stays wedged.
        kotlinx.coroutines.delay(120L)
        assertTrue(abortedNative)
        assertFalse(gate.busy.value)
        assertEquals(1, stuckNotifications)

        // Submitting while mutex is still held must fail and notify stuck again.
        assertFalse(gate.submit {})
        assertEquals(2, stuckNotifications)

        release.complete(Unit)
    }

    @Test
    fun consoleControllerStreamsRingBufferAndHistory() = runBlocking {
        val historyFile = tempFolder.newFile(".console-history")
        val controller = ConsoleController(
            scope = this,
            historyFileProvider = { historyFile },
            ioDispatcher = Dispatchers.Unconfined,
            maxLines = 3,
            maxHistory = 2,
        )

        controller.appendChunk("\u001B[32mline1\u001B[0m\nline2\npartial")
        assertEquals(2, controller.lines.value.size)
        assertEquals("line1", controller.lines.value[0].plain)

        controller.appendChunk("-end", flush = true)
        assertEquals(3, controller.lines.value.size)
        assertEquals("partial-end", controller.lines.value[2].raw)

        // Appending a 4th line trims the oldest and keeps monotonic IDs.
        controller.appendLine("line4")
        assertEquals(3, controller.lines.value.size)
        assertEquals("line2", controller.lines.value[0].raw)
        assertEquals("line4", controller.lines.value[2].raw)
        assertEquals(4, controller.consoleCount.value)
        assertTrue(controller.lines.value[2].id > controller.lines.value[0].id)

        // History deduplicates consecutive commands and caps at maxHistory.
        controller.addHistory("hf search")
        controller.addHistory("hf search")
        controller.addHistory("lf search")
        controller.addHistory("hw status")
        assertEquals(listOf("lf search", "hw status"), controller.history.value)

        controller.clearConsole()
        assertTrue(controller.lines.value.isEmpty())
    }
}
