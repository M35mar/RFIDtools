// Console output buffer, line ring, command history, and last parsed tag result.
// Pure Kotlin + Coroutines so all console state invariants are JVM-testable.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.ui.console

import com.farmacia.pm3android.ui.results.TagInfo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicLong

internal class ConsoleController(
    private val scope: CoroutineScope,
    private val historyFileProvider: () -> File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxLines: Int = MAX_CONSOLE_LINES,
    private val maxHistory: Int = MAX_HISTORY,
) {
    private val linesLock = Any()
    private val historyLock = Any()
    private val nextLineId = AtomicLong(1L)
    private val streamBuffer = ConsoleLineBuffer()

    private val linesFlow = MutableStateFlow<List<ConsoleLine>>(emptyList())
    val lines: StateFlow<List<ConsoleLine>> = linesFlow

    private val consoleCountFlow = MutableStateFlow(0)
    val consoleCount: StateFlow<Int> = consoleCountFlow

    private val historyFlow = MutableStateFlow<List<String>>(emptyList())
    val history: StateFlow<List<String>> = historyFlow

    private val lastResultFlow = MutableStateFlow<TagInfo?>(null)
    val lastResult: StateFlow<TagInfo?> = lastResultFlow

    fun loadHistory() {
        scope.launch(ioDispatcher) {
            val saved = runCatching {
                val file = historyFileProvider()
                if (!file.isFile) {
                    emptyList()
                } else {
                    file.readLines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .takeLast(maxHistory)
                }
            }.getOrDefault(emptyList())
            if (saved.isNotEmpty() && historyFlow.value.isEmpty()) {
                historyFlow.value = saved
            }
        }
    }

    fun setLastResult(tag: TagInfo?) {
        lastResultFlow.value = tag
    }

    fun clearConsole() {
        synchronized(linesLock) {
            streamBuffer.clear()
            linesFlow.value = emptyList()
        }
        lastResultFlow.value = null
    }

    fun clearHistory() {
        historyFlow.value = emptyList()
        persistHistory()
    }

    fun addHistory(command: String) {
        val current = historyFlow.value
        if (current.lastOrNull() == command) return
        historyFlow.value = (current + command).takeLast(maxHistory)
        persistHistory()
    }

    fun appendLine(line: String) {
        appendLines(listOf(line))
    }

    fun appendLines(added: List<String>) {
        if (added.isEmpty()) return
        synchronized(linesLock) {
            appendLinesLocked(added)
        }
    }

    /** Adds each non-empty line of a console output chunk. */
    fun appendQuietly(text: String) {
        if (text.isBlank()) return
        val toAdd = text.split('\n')
            .map { it.trimEnd('\r') }
            .dropLastWhile { it.isEmpty() }
        if (toAdd.any { it.isNotEmpty() }) {
            appendLines(toAdd)
        }
    }

    /** Adds the complete lines carried by a streamed chunk under [linesLock]. */
    fun appendChunk(text: String, flush: Boolean = false) {
        synchronized(linesLock) {
            appendLinesLocked(streamBuffer.append(text, flush))
        }
    }

    private fun appendLinesLocked(added: List<String>) {
        if (added.isEmpty()) return
        val wrapped = added.map { ConsoleLine(nextLineId.getAndIncrement(), it) }
        val current = linesFlow.value
        val combinedSize = current.size + wrapped.size
        val next = if (combinedSize <= maxLines) {
            ArrayList<ConsoleLine>(combinedSize).apply {
                addAll(current)
                addAll(wrapped)
            }
        } else {
            val drop = combinedSize - maxLines
            ArrayList<ConsoleLine>(maxLines).apply {
                if (drop < current.size) {
                    addAll(current.subList(drop, current.size))
                    addAll(wrapped)
                } else {
                    addAll(wrapped.subList(drop - current.size, wrapped.size))
                }
            }
        }
        linesFlow.value = next
        consoleCountFlow.value += wrapped.size
    }

    private fun persistHistory() {
        scope.launch(ioDispatcher) {
            synchronized(historyLock) {
                // Always snapshot the latest history inside historyLock so
                // out-of-order IO coroutines never overwrite newer entries.
                val snapshot = historyFlow.value.joinToString("\n")
                runCatching {
                    val file = historyFileProvider()
                    val tmp = File(file.parentFile, "${file.name}.tmp")
                    tmp.writeText(snapshot)
                    if (!tmp.renameTo(file)) {
                        file.writeText(snapshot)
                        tmp.delete()
                    }
                }
            }
        }
    }

    companion object {
        const val MAX_CONSOLE_LINES = 5_000
        const val MAX_HISTORY = 100
    }
}
