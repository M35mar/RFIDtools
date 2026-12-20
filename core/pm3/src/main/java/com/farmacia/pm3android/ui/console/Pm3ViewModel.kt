// ViewModel shared by all tabs. The native client accepts one command at a
// time, so PM3 work is serialised with a busy flag; file operations have a
// separate flag so they can run while the console is idle.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.ui.console

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.farmacia.pm3android.BuildConfig
import com.farmacia.pm3android.R
import com.farmacia.pm3android.data.AppPreferences
import com.farmacia.pm3android.data.AppSettings
import com.farmacia.pm3android.data.ConnectionMode
import com.farmacia.pm3android.data.Pm3File
import com.farmacia.pm3android.data.Pm3FileFilter
import com.farmacia.pm3android.data.Pm3Script
import com.farmacia.pm3android.data.Pm3ScriptStore
import com.farmacia.pm3android.data.ScriptLanguage
import com.farmacia.pm3android.data.ThemeMode
import com.farmacia.pm3android.pm3.BluetoothAdapterState
import com.farmacia.pm3android.pm3.BluetoothDeviceInfo
import com.farmacia.pm3android.pm3.BluetoothLink
import com.farmacia.pm3android.pm3.BluetoothPermissions
import com.farmacia.pm3android.pm3.Pm3Client
import com.farmacia.pm3android.pm3.Pm3ConnectionState
import com.farmacia.pm3android.pm3.Pm3Native
import com.farmacia.pm3android.pm3.Pm3OperationService
import com.farmacia.pm3android.pm3.Pm3PythonRunner
import com.farmacia.pm3android.pm3.Pm3Resources
import com.farmacia.pm3android.pm3.Pm3Transport
import com.farmacia.pm3android.ui.results.TagInfo
import com.farmacia.pm3android.ui.results.TagParsers
import com.farmacia.pm3android.update.ApkInstaller
import com.farmacia.pm3android.update.ReleaseCheck
import com.farmacia.pm3android.update.ReleaseInfo
import com.farmacia.pm3android.update.UpdateManager
import com.farmacia.pm3android.update.UpdateState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** One console line with a stable monotonic ID for O(1) LazyColumn diffing. */
data class ConsoleLine(
    val id: Long,
    val raw: String,
) {
    /** Lazily cached ANSI-stripped text so live search avoids re-running regexes. */
    val plain: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ConsoleAnsi.stripAnsi(raw)
    }
}

data class Pm3DeviceInfo(
    val name: String,
    val manufacturer: String?,
    val product: String?,
    val serial: String?,
    val vendorId: Int,
    val productId: Int,
    val deviceId: Int,
    val interfaceCount: Int,
    val endpointCount: Int,
    val hasPermission: Boolean,
    val descriptor: String,
)

class Pm3ViewModel(application: Application) : AndroidViewModel(application) {

    private companion object {
        private const val BLUETOOTH_SCAN_MS = 15_000L

        /**
         * How long the UI waits for the embedded client to return after a link
         * abort. Past this point the native call is considered stuck: the UI is
         * re-enabled but the exec mutex stays held, so no second command can
         * run on the client that is still busy.
         */
        private const val ABORT_GRACE_MS = 8_000L

        private val NATIVE_BLUETOOTH_CONNECT =
            Regex("^hw\\s+connect\\s+(bt|ble):", RegexOption.IGNORE_CASE)
    }

    private val client = Pm3Client(application)
    private val preferences = AppPreferences(application)
    private val updateManager = UpdateManager(application)

    // A buffered channel, not a shared flow: an error emitted while no
    // collector is active (rotation, screen change) must not disappear.
    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private val executionGate = ExecutionGate(
        scope = viewModelScope,
        abortGraceMs = ABORT_GRACE_MS,
        onResetStop = { Pm3Native.resetStop() },
        onStartForeground = { Pm3OperationService.start(getApplication()) },
        onStopForeground = { Pm3OperationService.stop(getApplication()) },
        onStuck = { notify(getApplication<Application>().getString(R.string.console_stuck)) },
    )

    private val consoleController = ConsoleController(
        scope = viewModelScope,
        historyFileProvider = { File(getApplication<Application>().filesDir, ".console-history") },
    )

    private val filesController = FilesController(
        app = application,
        scope = viewModelScope,
        preferences = preferences,
        notify = ::notify,
    )

    private val updateController = UpdateController(
        app = application,
        scope = viewModelScope,
        preferences = preferences,
        updateManager = updateManager,
        notify = ::notify,
    )

    val connectionState: StateFlow<Pm3ConnectionState> = client.state
    val connectLog: StateFlow<String> = client.connectLog
    val waitingInput: StateFlow<Boolean> = client.waitingInput
    val settings: StateFlow<AppSettings> = preferences.settings

    private val deviceFlow = MutableStateFlow<Pm3DeviceInfo?>(null)
    val device: StateFlow<Pm3DeviceInfo?> = deviceFlow

    // One unified Bluetooth list: bonded Classic units and BLE scan results.
    private val bluetoothDevicesFlow = MutableStateFlow<List<BluetoothDeviceInfo>>(emptyList())
    val bluetoothDevices: StateFlow<List<BluetoothDeviceInfo>> = bluetoothDevicesFlow

    private val bluetoothScanningFlow = MutableStateFlow(false)
    val bluetoothScanning: StateFlow<Boolean> = bluetoothScanningFlow

    private val bluetoothStateFlow = MutableStateFlow(BluetoothAdapterState.UNSUPPORTED)
    val bluetoothState: StateFlow<BluetoothAdapterState> = bluetoothStateFlow

    private val bondedBluetooth = ConcurrentHashMap<String, BluetoothDeviceInfo>()
    private val scannedBluetooth = ConcurrentHashMap<String, BluetoothDeviceInfo>()
    private var bluetoothScanJob: Job? = null

    val files: StateFlow<List<Pm3File>> = filesController.files
    val scripts: StateFlow<List<Pm3Script>> = filesController.scripts
    val filesLoading: StateFlow<Boolean> = filesController.filesLoading
    val fileOpBusy: StateFlow<Boolean> = filesController.fileOpBusy

    private val resourcesInstalledFlow = MutableStateFlow(
        Pm3Resources.isInstalled(application),
    )
    val resourcesInstalled: StateFlow<Boolean> = resourcesInstalledFlow

    val busy: StateFlow<Boolean> = executionGate.busy
    val lines: StateFlow<List<ConsoleLine>> = consoleController.lines
    val consoleCount: StateFlow<Int> = consoleController.consoleCount
    val history: StateFlow<List<String>> = consoleController.history
    val lastResult: StateFlow<TagInfo?> = consoleController.lastResult

    val updateState: StateFlow<UpdateState> = updateController.updateState
    val updatePrompt: StateFlow<ReleaseInfo?> = updateController.updatePrompt

    /** True only while a user-initiated disconnect() is running. */
    @Volatile
    private var disconnecting = false

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> refreshDevice()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    // A detach only matters when the active link is USB: the
                    // Bluetooth transports stay up while the cable is pulled.
                    val wasConnected = connectionState.value != Pm3ConnectionState.DISCONNECTED &&
                        client.transport.value == Pm3Transport.USB
                    refreshDevice()
                    if (wasConnected) {
                        notify(getApplication<Application>().getString(R.string.device_detached_message))
                        abortExecution()
                    }
                }
            }
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR,
                    )
                    refreshBluetooth()
                    if (state == BluetoothAdapter.STATE_TURNING_OFF ||
                        state == BluetoothAdapter.STATE_OFF
                    ) {
                        stopBluetoothScan()
                        abortBluetoothIfActive()
                    }
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = IntentCompat.getParcelableExtra(
                        intent,
                        BluetoothDevice.EXTRA_DEVICE,
                        BluetoothDevice::class.java,
                    )
                    val selected = preferences.settings.value.bluetoothAddress
                    if (device != null && selected != null &&
                        !selected.equals(device.address, ignoreCase = true)
                    ) {
                        return
                    }
                    abortBluetoothIfActive()
                }

                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> refreshBluetooth()
            }
        }
    }

    init {
        consoleController.loadHistory()
        // BLE and socket losses have no Android broadcast: the client reports
        // them, and the console has to stop waiting for a command that will
        // never return.
        viewModelScope.launch {
            client.linkLost.collect { reason ->
                notify(reason)
                abortExecution()
            }
        }
        // Flush any partial prompt line (e.g. io.write("Select > ")) right away
        // when a Lua script pauses for interactive input.
        viewModelScope.launch {
            client.waitingInput.collect { waiting ->
                if (waiting) {
                    appendChunk("", flush = true)
                }
            }
        }
        ContextCompat.registerReceiver(
            application,
            usbReceiver,
            IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        ContextCompat.registerReceiver(
            application,
            bluetoothReceiver,
            IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        refreshDevice()
        refreshBluetooth()
        refreshFiles()
        refreshScripts()
        if (preferences.settings.value.autoCheckUpdates) {
            checkForUpdates(manual = false)
        }
    }

    fun refreshDevice() {
        val found = client.foundDevice()
        deviceFlow.value = found?.let { dev ->
            val serial = runCatching { dev.serialNumber }.getOrNull()
            var endpointCount = 0
            for (index in 0 until dev.interfaceCount) {
                endpointCount += dev.getInterface(index).endpointCount
            }
            Pm3DeviceInfo(
                name = dev.deviceName.substringAfterLast('/'),
                manufacturer = dev.manufacturerName,
                product = dev.productName,
                serial = serial,
                vendorId = dev.vendorId,
                productId = dev.productId,
                deviceId = dev.deviceId,
                interfaceCount = dev.interfaceCount,
                endpointCount = endpointCount,
                hasPermission = client.hasPermission(dev),
                descriptor = client.describeDevice(dev),
            )
        }
    }

    fun refreshBluetooth() {
        bluetoothStateFlow.value = if (!client.bluetoothSupported()) {
            BluetoothAdapterState.UNSUPPORTED
        } else {
            client.bluetoothState()
        }
        val bonded = if (bluetoothStateFlow.value == BluetoothAdapterState.ON) {
            client.bondedClassicDevices()
        } else {
            emptyList()
        }
        bondedBluetooth.clear()
        bonded.forEach { bondedBluetooth[bluetoothKey(it)] = it }
        publishBluetoothDevices()
    }

    fun setConnectionMode(mode: ConnectionMode) {
        if (mode == preferences.settings.value.connectionMode) return
        // Transport changes only while idle: the native client owns one link.
        if (busy.value || connectionState.value != Pm3ConnectionState.DISCONNECTED) return
        stopBluetoothScan()
        preferences.setConnectionMode(mode)
        if (mode == ConnectionMode.BLUETOOTH) refreshBluetooth()
    }

    fun selectBluetoothDevice(info: BluetoothDeviceInfo) {
        preferences.setBluetoothDevice(info.address, info.name, info.link)
    }

    fun startBluetoothScan() {
        if (bluetoothScanningFlow.value) return
        val app = getApplication<Application>()
        refreshBluetooth()
        when (bluetoothStateFlow.value) {
            BluetoothAdapterState.ON -> Unit
            BluetoothAdapterState.PERMISSION_REQUIRED -> {
                notify(app.getString(R.string.device_bt_permissions))
                return
            }
            BluetoothAdapterState.OFF -> {
                notify(app.getString(R.string.device_bt_disabled))
                return
            }
            BluetoothAdapterState.UNSUPPORTED -> {
                notify(app.getString(R.string.device_bt_unsupported))
                return
            }
        }
        if (!BluetoothPermissions.has(app, scan = true)) {
            notify(app.getString(R.string.device_bt_permissions))
            return
        }

        scannedBluetooth.clear()
        publishBluetoothDevices()
        bluetoothScanningFlow.value = true

        val onFound: (BluetoothDeviceInfo) -> Unit = { info ->
            scannedBluetooth[bluetoothKey(info)] = info
            publishBluetoothDevices()
        }
        // Classic discovery and the BLE scan run together; each stops on its
        // own system timeout, so the shared job only bounds the UI state.
        val classicStarted = client.classicBluetooth.startDiscovery(onFound) {}
        val leStarted = client.bleBluetooth.startScan(onFound) {}
        if (!classicStarted && !leStarted) {
            bluetoothScanningFlow.value = false
            notify(app.getString(R.string.device_bt_empty))
            return
        }

        bluetoothScanJob?.cancel()
        bluetoothScanJob = viewModelScope.launch {
            delay(BLUETOOTH_SCAN_MS)
            stopBluetoothScan()
        }
    }

    fun stopBluetoothScan() {
        bluetoothScanJob?.cancel()
        bluetoothScanJob = null
        client.classicBluetooth.stopDiscovery()
        client.bleBluetooth.stopScan()
        bluetoothScanningFlow.value = false
    }

    private fun abortBluetoothIfActive() {
        val transport = client.transport.value
        if (transport != Pm3Transport.BT_CLASSIC && transport != Pm3Transport.BT_LE) return
        if (connectionState.value == Pm3ConnectionState.DISCONNECTED) return
        // Only ignore while a user-initiated disconnect() is tearing the link
        // down; an unexpected drop during a running command MUST abort it.
        if (disconnecting) return
        notify(getApplication<Application>().getString(R.string.device_bt_lost_message))
        abortExecution()
    }

    private fun bluetoothKey(info: BluetoothDeviceInfo): String =
        "${info.address}|${info.link}"

    private fun publishBluetoothDevices() {
        val merged = LinkedHashMap<String, BluetoothDeviceInfo>()
        bondedBluetooth.forEach { (key, info) -> merged[key] = info }
        scannedBluetooth.forEach { (key, info) ->
            val existing = merged[key]
            merged[key] = if (existing == null) {
                info
            } else {
                existing.copy(
                    name = existing.name ?: info.name,
                    rssi = info.rssi ?: existing.rssi,
                    bonded = existing.bonded || info.bonded,
                )
            }
        }
        bluetoothDevicesFlow.value = merged.values.sortedWith(
            compareByDescending<BluetoothDeviceInfo> { it.isProxmark }
                .thenByDescending { it.bonded }
                .thenBy { it.displayName.lowercase() },
        )
    }

    fun refreshFiles() = filesController.refreshFiles()

    fun connect() {
        if (busy.value || connectionState.value == Pm3ConnectionState.CONNECTED) {
            return
        }
        val settings = preferences.settings.value
        val transport = when {
            settings.connectionMode == ConnectionMode.USB -> Pm3Transport.USB
            settings.bluetoothLink == BluetoothLink.LE -> Pm3Transport.BT_LE
            else -> Pm3Transport.BT_CLASSIC
        }
        val address = settings.bluetoothAddress
        submitWork {
            appendQuietly(client.connect(transport, address))
            refreshDevice()
            refreshResourcesState()
        }
    }

    fun disconnect() {
        if (connectionState.value == Pm3ConnectionState.CONNECTING) {
            cancelActiveConnect()
            return
        }
        if (busy.value) return
        submitWork {
            disconnecting = true
            try {
                client.disconnect()
                appendQuietly(getApplication<Application>().getString(R.string.device_disconnected_message))
                refreshDevice()
            } finally {
                disconnecting = false
            }
        }
    }

    /** Returns true if the command was accepted (used to keep the input text). */
    fun runCommand(cmd: String): Boolean {
        val command = cmd.trim()
        if (command.isEmpty() ||
            busy.value ||
            connectionState.value != Pm3ConnectionState.CONNECTED
        ) {
            return false
        }
        // The embedded client is built without BlueZ: transport selection is
        // app-side, so `hw connect bt:/ble:` cannot work here.
        if (NATIVE_BLUETOOTH_CONNECT.containsMatchIn(command)) {
            appendLine("> $command")
            addHistory(command)
            appendLine(getApplication<Application>().getString(R.string.console_bt_transport_hint))
            return true
        }
        // Python scripts run in the Chaquopy runtime, not in the native client.
        // Intercept only an exact `script run name.py ...` so other client
        // commands keep their normal path.
        parsePythonCommand(command)?.let { (script, arguments) ->
            return runPythonScript(script, arguments, command)
        }
        appendLine("> $command")
        addHistory(command)
        consoleController.setLastResult(null)
        return submitWork(foreground = true) {
            val captured = StringBuilder()
            try {
                val output = client.exec(command) { chunk ->
                    captured.append(chunk)
                    appendChunk(chunk)
                }
                captured.append(output)
                appendChunk(output, flush = true)
                consoleController.setLastResult(
                    TagParsers.parse(
                        command,
                        ConsoleAnsi.stripAnsi(captured.toString()),
                    ),
                )
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                appendChunk("", flush = true)
                appendQuietly(
                    getApplication<Application>().getString(
                        R.string.console_error,
                        errorText(t),
                    ),
                )
            }
        }
    }

    /** Delivers interactive input to a waiting Lua script menu/prompt. */
    fun sendScriptInput(input: String): Boolean {
        if (!waitingInput.value) return false
        client.sendInput(input)
        return true
    }

    /**
     * One-tap handoff from the phone-NFC inspector to the Proxmark3 console:
     * runs immediately if connected, or stages the command into history and
     * prints a console hint so the user can connect and run it with 1 tap.
     */
    fun handOffCommandFromNfc(cmd: String) {
        val command = cmd.trim()
        if (command.isEmpty()) return
        if (runCommand(command)) return
        addHistory(command)
        val msg = getApplication<Application>().getString(
            R.string.inspect_pm3_queued_hint,
            command,
        )
        appendLine(msg)
        notify(msg)
    }

    /**
     * Asks the running command or script to stop. Cooperative: the client ends
     * the command at its next cancellation point, so the UI stays busy until
     * the native call returns.
     */
    fun stopCurrent(): Boolean {
        if (connectionState.value == Pm3ConnectionState.CONNECTING) {
            cancelActiveConnect()
            return true
        }
        if (!busy.value) return false
        appendLine(getApplication<Application>().getString(R.string.console_stopping))
        client.requestStop()
        return true
    }

    private fun cancelActiveConnect() {
        appendLine(getApplication<Application>().getString(R.string.console_stopping))
        executionGate.cancelActive { client.cancelConnect() }
    }

    fun clearConsole() = consoleController.clearConsole()

    fun clearHistory() = consoleController.clearHistory()

    fun deleteFile(entry: Pm3File) = filesController.deleteFile(entry)

    fun importFile(uri: Uri) = filesController.importFile(uri)

    fun refreshScripts() = filesController.refreshScripts()

    fun importScript(uri: Uri) = filesController.importScript(uri)

    fun deleteScript(script: Pm3Script) = filesController.deleteScript(script)

    /**
     * Runs a user script through the normal console path. Arguments are kept
     * verbatim because this is the public `script run` interface; the file
     * name itself was sanitized on import.
     */
    fun runScript(script: Pm3Script, arguments: String): Boolean {
        val suffix = arguments.trim().take(512)
        val command = if (suffix.isEmpty()) {
            "script run ${script.name}"
        } else {
            "script run ${script.name} $suffix"
        }
        return if (script.language == ScriptLanguage.PYTHON) {
            runPythonScript(script, suffix, command)
        } else {
            runCommand(command)
        }
    }

    private fun runPythonScript(
        script: Pm3Script,
        arguments: String,
        command: String,
    ): Boolean {
        if (busy.value || connectionState.value != Pm3ConnectionState.CONNECTED) {
            return false
        }
        appendLine("> $command")
        addHistory(command)
        consoleController.setLastResult(null)
        val app = getApplication<Application>()
        return submitWork(foreground = true) {
            try {
                val output = withContext(Dispatchers.IO) {
                    // Run the installed mirror so sibling modules in
                    // .proxmark3/pyscripts are importable. Fall back to the
                    // original if the mirror is missing.
                    val mirror = File(
                        Pm3ScriptStore.activeDirectory(app, ScriptLanguage.PYTHON),
                        script.name,
                    )
                    val executable = if (mirror.isFile) mirror else script.file
                    Pm3PythonRunner.run(app, executable, arguments) { chunk ->
                        appendChunk(chunk)
                    }
                }
                appendChunk(output, flush = true)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                appendQuietly(
                    app.getString(R.string.scripts_python_failed, errorText(t)),
                )
            }
        }
    }

    /**
     * Recognises `script run name.py [args]` and resolves the script in the
     * installed pyscripts directory. The name is kept to a single path
     * component so a console command cannot escape that directory.
     */
    private fun parsePythonCommand(command: String): Pair<Pm3Script, String>? {
        if (!command.startsWith("script run ")) return null
        val rest = command.removePrefix("script run ").trim()
        val name = rest.substringBefore(' ')
        if (!name.endsWith(".py", ignoreCase = true) ||
            '/' in name ||
            '\\' in name
        ) {
            return null
        }
        val app = getApplication<Application>()
        val file = File(Pm3ScriptStore.activeDirectory(app, ScriptLanguage.PYTHON), name)
        if (!file.isFile) return null
        val script = Pm3Script(
            file = file,
            name = file.name,
            language = ScriptLanguage.PYTHON,
            size = file.length(),
            lastModified = file.lastModified(),
        )
        val arguments = rest.removePrefix(name).trim().take(512)
        return script to arguments
    }

    fun exportFile(uri: Uri, entry: Pm3File) = filesController.exportFile(uri, entry)

    fun backupSettings(uri: Uri) = filesController.backupSettings(uri)

    fun restoreSettings(uri: Uri) = filesController.restoreSettings(uri)

    fun resetResources() {
        val app = getApplication<Application>()
        if (connectionState.value != Pm3ConnectionState.DISCONNECTED) {
            notify(app.getString(R.string.settings_resources_busy))
            return
        }
        val accepted = submitWork {
            filesController.beginFileOp()
            try {
                client.resetResources()
                refreshResourcesState()
                notify(app.getString(R.string.settings_resources_reset))
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                notify(t.message ?: t.javaClass.simpleName)
            } finally {
                filesController.endFileOp()
            }
        }
        if (!accepted) {
            notify(app.getString(R.string.settings_resources_busy))
        }
    }

    fun diagnostics(): String {
        val app = getApplication<Application>()
        val device = deviceFlow.value
        val log = connectLog.value
        return buildString {
            appendLine("RFIDtools diagnostics")
            appendLine("app: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("app commit: ${BuildConfig.APP_GIT_COMMIT}")
            appendLine("client commit: ${BuildConfig.PM3_CLIENT_COMMIT}")
            appendLine("connection: ${connectionState.value}")
            appendLine("transport: ${client.transport.value ?: "-"}")
            appendLine("busy: ${busy.value}")
            appendLine("android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
            appendLine("device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            appendLine("home: ${Pm3Resources.home(app).absolutePath}")
            if (device == null) {
                appendLine("usb: no device")
            } else {
                appendLine("usb permission: ${device.hasPermission}")
                appendLine(device.descriptor)
            }
            val settings = preferences.settings.value
            appendLine("mode: ${settings.connectionMode}")
            appendLine("bluetooth: ${bluetoothStateFlow.value}")
            appendLine(
                "bluetooth device: " +
                    (settings.bluetoothAddress?.let { address ->
                        BluetoothDeviceInfo(
                            name = settings.bluetoothName,
                            address = address,
                            link = settings.bluetoothLink,
                        ).maskedAddress + " (${settings.bluetoothLink})"
                    } ?: "none"),
            )
            appendLine("bluetooth scan: ${bluetoothScanningFlow.value}")
            if (log.isNotBlank()) {
                appendLine("connect log:")
                appendLine(log.trim())
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) = preferences.setThemeMode(mode)
    fun setDynamicColor(enabled: Boolean) = preferences.setDynamicColor(enabled)
    fun setConsoleFontSize(sizeSp: Int) = preferences.setConsoleFontSize(sizeSp)
    fun setConfirmDelete(enabled: Boolean) = preferences.setConfirmDelete(enabled)
    fun setKeepScreenOn(enabled: Boolean) = preferences.setKeepScreenOn(enabled)
    fun setFollowConsole(enabled: Boolean) = preferences.setFollowConsole(enabled)
    fun setConsoleColors(enabled: Boolean) = preferences.setConsoleColors(enabled)
    fun setAutoCheckUpdates(enabled: Boolean) = preferences.setAutoCheckUpdates(enabled)

    // -----------------------------------------------------------------------
    // In-app updates
    // -----------------------------------------------------------------------

    fun checkForUpdates(manual: Boolean) = updateController.checkForUpdates(manual)

    fun dismissUpdatePrompt() = updateController.dismissUpdatePrompt()

    fun downloadUpdate() = updateController.downloadUpdate()

    fun installUpdate() = updateController.installUpdate()

    fun notify(text: String) {
        messageChannel.trySend(text)
    }

    override fun onCleared() {
        runCatching { getApplication<Application>().unregisterReceiver(usbReceiver) }
        runCatching { getApplication<Application>().unregisterReceiver(bluetoothReceiver) }
        runCatching { Pm3OperationService.stop(getApplication()) }
        stopBluetoothScan()
        // Closing the native client can block behind a running command. Release
        // the transport synchronously, then let native cleanup finish off the
        // main thread so Activity teardown cannot hit an ANR.
        val client = client
        Thread({ runCatching { client.closeNow() } }, "pm3-close").apply {
            isDaemon = true
            start()
        }
    }

    private fun refreshResourcesState() {
        resourcesInstalledFlow.value = Pm3Resources.isInstalled(getApplication())
    }

    private fun errorText(t: Throwable): String =
        t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName

    private fun submitWork(
        foreground: Boolean = false,
        block: suspend () -> Unit,
    ): Boolean = executionGate.submit(foreground = foreground, block = block)

    private fun abortExecution() = executionGate.abortExecution { client.abortNow() }

    private fun addHistory(command: String) = consoleController.addHistory(command)

    private fun appendLine(line: String) = consoleController.appendLine(line)

    private fun appendQuietly(text: String) = consoleController.appendQuietly(text)

    private fun appendChunk(text: String, flush: Boolean = false) =
        consoleController.appendChunk(text, flush)
}
