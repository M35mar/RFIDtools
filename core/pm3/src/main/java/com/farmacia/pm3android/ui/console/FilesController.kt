// Files, user scripts, and settings backup/restore controller extracted from Pm3ViewModel.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.ui.console

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import com.farmacia.pm3android.R
import com.farmacia.pm3android.data.AppPreferences
import com.farmacia.pm3android.data.Pm3File
import com.farmacia.pm3android.data.Pm3FileFilter
import com.farmacia.pm3android.data.Pm3Script
import com.farmacia.pm3android.data.Pm3ScriptStore
import com.farmacia.pm3android.data.StreamCopy
import com.farmacia.pm3android.pm3.Pm3Resources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

internal class FilesController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val preferences: AppPreferences,
    private val notify: (String) -> Unit,
) {
    private val filesFlow = MutableStateFlow<List<Pm3File>>(emptyList())
    val files: StateFlow<List<Pm3File>> = filesFlow

    private val scriptsFlow = MutableStateFlow<List<Pm3Script>>(emptyList())
    val scripts: StateFlow<List<Pm3Script>> = scriptsFlow

    private val filesLoadingFlow = MutableStateFlow(false)
    val filesLoading: StateFlow<Boolean> = filesLoadingFlow

    private val activeFileOps = AtomicInteger(0)
    private val fileOpBusyFlow = MutableStateFlow(false)
    val fileOpBusy: StateFlow<Boolean> = fileOpBusyFlow

    fun refreshFiles() {
        if (filesLoadingFlow.value) return
        scope.launch {
            filesLoadingFlow.value = true
            try {
                filesFlow.value = withContext(Dispatchers.IO) {
                    val home = Pm3Resources.home(app)
                    if (!home.isDirectory) return@withContext emptyList()
                    home.walkTopDown()
                        .onEnter { dir -> dir == home || shouldEnter(dir, home) }
                        .filter { it.isFile }
                        .mapNotNull { file ->
                            val rel = file.relativeTo(home).path.replace('\\', '/')
                            if (!Pm3FileFilter.isVisible(rel)) return@mapNotNull null
                            Pm3File(
                                file = file,
                                relativePath = rel,
                                size = file.length(),
                                lastModified = file.lastModified(),
                                category = Pm3FileFilter.categoryOf(rel),
                            )
                        }
                        .sortedWith(
                            compareByDescending<Pm3File> { it.lastModified }
                                .thenBy { it.relativePath },
                        )
                        .toList()
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                notify(app.getString(R.string.files_refresh_failed, errorText(t)))
            } finally {
                filesLoadingFlow.value = false
            }
        }
    }

    fun deleteFile(entry: Pm3File) {
        val home = Pm3Resources.home(app)
        if (!Pm3FileFilter.isVisible(entry.relativePath) ||
            !Pm3FileFilter.isInsideHome(home, entry.file)
        ) {
            notify(app.getString(R.string.files_protected))
            return
        }
        beginFileOp()
        scope.launch {
            try {
                val deleted = withContext(Dispatchers.IO) { entry.file.delete() }
                if (deleted) {
                    notify(app.getString(R.string.files_deleted))
                    refreshFiles()
                } else {
                    notify(app.getString(R.string.files_delete_failed, entry.file.name))
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                notify(app.getString(R.string.files_delete_failed, entry.file.name))
            } finally {
                endFileOp()
            }
        }
    }

    fun importFile(uri: Uri) {
        beginFileOp()
        scope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    val home = Pm3Resources.home(app)
                    val displayName = queryDisplayName(uri) ?: "import-${System.currentTimeMillis()}.bin"
                    val safeName = sanitizeFileName(displayName)
                    val input = app.contentResolver.openInputStream(uri)
                        ?: throw IOException(app.getString(R.string.common_input_unavailable))
                    val destination = createExclusiveTarget(home, safeName)
                    try {
                        input.use { source ->
                            destination.outputStream().buffered().use { sink ->
                                copyLimited(source, sink)
                            }
                        }
                    } catch (t: Throwable) {
                        destination.delete()
                        throw t
                    }
                    destination
                }
                notify(app.getString(R.string.files_imported, target.name))
                refreshFiles()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                notify(app.getString(R.string.files_import_failed, errorText(t)))
            } finally {
                endFileOp()
            }
        }
    }

    fun exportFile(uri: Uri, entry: Pm3File) {
        beginFileOp()
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = app.contentResolver.openOutputStream(uri)
                        ?: throw IOException(app.getString(R.string.common_output_unavailable))
                    output.use { sink ->
                        entry.file.inputStream().use { source -> source.copyTo(sink) }
                    }
                }
                notify(app.getString(R.string.files_exported))
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                notify(app.getString(R.string.files_export_failed, errorText(t)))
            } finally {
                endFileOp()
            }
        }
    }

    fun refreshScripts() {
        scope.launch {
            try {
                scriptsFlow.value = withContext(Dispatchers.IO) {
                    Pm3ScriptStore.list(app)
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                scriptsFlow.value = emptyList()
            }
        }
    }

    fun importScript(uri: Uri) {
        beginFileOp()
        scope.launch {
            try {
                val name = withContext(Dispatchers.IO) {
                    queryDisplayName(uri)
                        ?: throw IOException(app.getString(R.string.common_input_unavailable))
                }
                val imported = withContext(Dispatchers.IO) {
                    val input = app.contentResolver.openInputStream(uri)
                        ?: throw IOException(app.getString(R.string.common_input_unavailable))
                    Pm3ScriptStore.import(app, name, input)
                }
                notify(app.getString(R.string.scripts_imported, imported.name))
                refreshScripts()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                notify(app.getString(R.string.scripts_import_failed, errorText(t)))
            } finally {
                endFileOp()
            }
        }
    }

    fun deleteScript(script: Pm3Script) {
        scope.launch {
            try {
                val deleted = withContext(Dispatchers.IO) {
                    Pm3ScriptStore.delete(app, script)
                }
                if (deleted) {
                    notify(app.getString(R.string.scripts_deleted))
                    refreshScripts()
                } else {
                    notify(app.getString(R.string.scripts_delete_failed, script.name))
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                notify(app.getString(R.string.scripts_delete_failed, script.name))
            }
        }
    }

    fun backupSettings(uri: Uri) {
        beginFileOp()
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = app.contentResolver.openOutputStream(uri)
                        ?: throw IOException(app.getString(R.string.common_output_unavailable))
                    output.bufferedWriter().use { it.write(preferences.backupJson()) }
                }
                notify(app.getString(R.string.settings_backup_done))
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                notify(app.getString(R.string.settings_backup_failed, errorText(t)))
            } finally {
                endFileOp()
            }
        }
    }

    fun restoreSettings(uri: Uri) {
        beginFileOp()
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val input = app.contentResolver.openInputStream(uri)
                        ?: throw IOException(app.getString(R.string.common_input_unavailable))
                    val text = input.bufferedReader().use { reader ->
                        val builder = StringBuilder()
                        val buffer = CharArray(8 * 1024)
                        while (true) {
                            val read = reader.read(buffer)
                            if (read < 0) break
                            builder.append(buffer, 0, read)
                            if (builder.length > MAX_SETTINGS_CHARS) {
                                throw IOException(app.getString(R.string.error_settings_too_large))
                            }
                        }
                        builder.toString()
                    }
                    preferences.restoreJson(text)
                }
                notify(app.getString(R.string.settings_restore_done))
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                notify(app.getString(R.string.settings_restore_failed, errorText(t)))
            } finally {
                endFileOp()
            }
        }
    }

    fun beginFileOp() {
        activeFileOps.incrementAndGet()
        fileOpBusyFlow.value = true
    }

    fun endFileOp() {
        val remaining = activeFileOps.decrementAndGet().coerceAtLeast(0)
        fileOpBusyFlow.value = remaining > 0
    }

    private fun shouldEnter(dir: File, home: File): Boolean {
        val relative = dir.relativeTo(home).path.replace('\\', '/')
        if (relative == ".proxmark3") return true
        if (relative.startsWith(".proxmark3/")) {
            return relative == ".proxmark3/logs" ||
                relative.startsWith(".proxmark3/logs/") ||
                relative == ".proxmark3/traces" ||
                relative.startsWith(".proxmark3/traces/")
        }
        return true
    }

    private fun queryDisplayName(uri: Uri): String? {
        val resolver = app.contentResolver
        val cursor = resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        ) ?: return null
        return cursor.use {
            if (!it.moveToFirst()) return@use null
            val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0) it.getString(index) else null
        }
    }

    private fun sanitizeFileName(name: String): String {
        val invalid = "\\/:*?\"<>|"
        val cleaned = buildString {
            for (char in name) {
                append(if (char in invalid || char.code < 0x20) '_' else char)
            }
        }
            .trim()
            .trimStart('.')
            .take(128)
        return cleaned.ifBlank { "import-${System.currentTimeMillis()}.bin" }
    }

    private fun createExclusiveTarget(home: File, name: String): File {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (true) {
            val candidate = if (counter == 1) {
                File(home, name)
            } else {
                File(home, "$stem-$counter$extension")
            }
            if (candidate.createNewFile()) return candidate
            counter++
            if (counter > 1_000) {
                throw IOException(app.getString(R.string.error_no_free_filename, name))
            }
        }
    }

    private fun copyLimited(source: InputStream, sink: OutputStream) {
        StreamCopy.copyLimited(
            source = source,
            sink = sink,
            maxBytes = StreamCopy.MAX_IMPORT_BYTES,
        ) {
            IOException(
                app.getString(
                    R.string.error_file_too_large,
                    (StreamCopy.MAX_IMPORT_BYTES / (1024 * 1024)).toInt(),
                ),
            )
        }
    }

    private fun errorText(t: Throwable): String =
        t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName

    companion object {
        private const val MAX_SETTINGS_CHARS = 256 * 1024
    }
}
