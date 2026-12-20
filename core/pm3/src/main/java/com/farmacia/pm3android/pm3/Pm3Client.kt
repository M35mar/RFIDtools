// Facade: everything the UI layer needs to talk to the in-process PM3 client.
//
// Connection sequence over the abstract-socket transport (the native client
// blocks in connect() until the bridge accepts):
//   1. install client resources into $HOME/.proxmark3
//   2. open the selected transport (USB CDC, Bluetooth Classic SPP or BLE)
//   3. start the bridge listener ("pm3.android"), wait for accept()
//   4. nativeOpen("socket:pm3.android") — the client connects and handshakes
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.pm3

import android.content.Context
import android.hardware.usb.UsbDevice
import com.farmacia.pm3android.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

enum class Pm3ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
}

enum class Pm3Transport {
    USB,
    BT_CLASSIC,
    BT_LE,
}

class Pm3Client(context: Context) {
    companion object {
        // Abstract socket name shared with the native client ("socket:pm3.android").
        private const val SOCKET_NAME = "pm3.android"
        private const val PORT = "socket:$SOCKET_NAME"
        private const val USB_PERMISSION_TIMEOUT_MS = 60_000L
        private const val STREAM_POLL_MS = 90L
    }

    private val applicationContext = context.applicationContext

    private val usb = UsbCdc(applicationContext)
    val classicBluetooth = BluetoothSpp(applicationContext)
    val bleBluetooth = BleSpp(applicationContext)

    private val lifeCycleMutex = Mutex()

    private val stateFlow = MutableStateFlow(Pm3ConnectionState.DISCONNECTED)
    private val connectLogFlow = MutableStateFlow("")
    private val transportFlow = MutableStateFlow<Pm3Transport?>(null)
    private val waitingInputFlow = MutableStateFlow(false)

    private val bridge = AtomicReference<LocalSocketBridge?>(null)
    private val openedPort = AtomicReference<Pm3Port?>(null)
    private val connectingBridge = AtomicReference<LocalSocketBridge?>(null)
    private val connectingPort = AtomicReference<Pm3Port?>(null)

    /** Serialises non-blocking state/ownership publication vs link-loss/abort. */
    private val stateLock = Any()

    private var homeReady = false

    @Volatile
    private var abortRequested = false

    /**
     * True only while a user-initiated [disconnect] is tearing the link down:
     * the socket end-of-stream and the BLE disconnect it causes must not be
     * reported as a lost connection. Never mutated by [abortNow].
     */
    @Volatile
    private var userClosing = false

    private val linkLostFlow = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** Emits once when the active link disappears without a user disconnect. */
    val linkLost: SharedFlow<String>
        get() = linkLostFlow

    val state: StateFlow<Pm3ConnectionState>
        get() = stateFlow

    val connectLog: StateFlow<String>
        get() = connectLogFlow

    /** Transport that owns the current connection, null while disconnected. */
    val transport: StateFlow<Pm3Transport?>
        get() = transportFlow

    /** True while a running Lua script is waiting for interactive user input. */
    val waitingInput: StateFlow<Boolean>
        get() = waitingInputFlow

    init {
        // A GATT link that dies must end the session: otherwise the native
        // command waits on a socket nobody serves and the UI stays busy.
        bleBluetooth.onLinkLost = { reason -> onTransportGone(reason, closeBridge = true) }
    }

    /**
     * Tears the session down after an unexpected link loss. The BLE path also
     * stops the bridge; the bridge's own EOF path has already stopped itself
     * and must not be joined from inside its callback.
     */
    private fun onTransportGone(reason: String?, closeBridge: Boolean) {
        val staleBridge: LocalSocketBridge?
        val staleConnectingBridge: LocalSocketBridge?
        val stalePort: Pm3Port?
        val staleConnectingPort: Pm3Port?
        synchronized(stateLock) {
            if (userClosing) return
            if (stateFlow.value == Pm3ConnectionState.DISCONNECTED) return
            abortRequested = true
            staleBridge = if (closeBridge) bridge.getAndSet(null) else {
                bridge.set(null)
                null
            }
            staleConnectingBridge = if (closeBridge) connectingBridge.getAndSet(null) else {
                connectingBridge.set(null)
                null
            }
            stalePort = openedPort.getAndSet(null)
            staleConnectingPort = connectingPort.getAndSet(null)
            transportFlow.value = null
            stateFlow.value = Pm3ConnectionState.DISCONNECTED
        }
        Pm3Native.stopRequested = true
        runCatching { Pm3Native.nativeAbort() }
        linkLostFlow.tryEmit(
            reason?.takeIf { it.isNotBlank() }
                ?: applicationContext.getString(R.string.device_bt_lost_message),
        )
        runCatching { staleBridge?.stop() }
        runCatching { staleConnectingBridge?.stop() }
        runCatching { stalePort?.close() }
        runCatching { staleConnectingPort?.close() }
    }

    fun foundDevice(): UsbDevice? = usb.findDevice()

    fun hasPermission(device: UsbDevice): Boolean = usb.hasPermission(device)

    fun describeDevice(device: UsbDevice): String = usb.describe(device)

    fun bluetoothSupported(): Boolean = classicBluetooth.isSupported()

    fun bluetoothState(): BluetoothAdapterState = classicBluetooth.adapterState()

    fun bondedClassicDevices(): List<BluetoothDeviceInfo> = classicBluetooth.bondedDevices()

    /**
     * Connects to the PM3. Returns the client log of the attempt; on success
     * the state is CONNECTED, otherwise it ends back at DISCONNECTED.
     */
    suspend fun connect(
        transport: Pm3Transport = Pm3Transport.USB,
        bluetoothAddress: String? = null,
    ): String = lifeCycleMutex.withLock {
        if (stateFlow.value == Pm3ConnectionState.CONNECTED) {
            return connectLogFlow.value
        }
        if (stateFlow.value == Pm3ConnectionState.CONNECTING) {
            return applicationContext.getString(R.string.connect_already_running)
        }
        abortRequested = false
        // The socket name is fixed, so anything left by a previous attempt must
        // be released before binding it again ("address already in use").
        withContext(Dispatchers.IO) {
            bridge.getAndSet(null)?.let { runCatching { it.stop() } }
            connectingBridge.getAndSet(null)?.let { runCatching { it.stop() } }
            openedPort.getAndSet(null)?.let { runCatching { it.close() } }
            connectingPort.getAndSet(null)?.let { runCatching { it.close() } }
        }
        stateFlow.value = Pm3ConnectionState.CONNECTING
        // Remember the transport while connecting too: a USB detach or a
        // Bluetooth ACL drop has to abort only its own link.
        transportFlow.value = transport
        connectLogFlow.value = ""

        var freshBridge: LocalSocketBridge? = null
        var freshPort: Pm3Port? = null

        try {
            prepareHome()

            freshPort = when (transport) {
                Pm3Transport.USB -> openUsbPort()
                Pm3Transport.BT_CLASSIC -> openClassicPort(bluetoothAddress)
                Pm3Transport.BT_LE -> openBlePort(bluetoothAddress)
            }
            connectingPort.set(freshPort)

            val (input, output) = freshPort.streams()
            if (abortRequested) error(applicationContext.getString(R.string.connect_cancelled))
            freshBridge = withContext(Dispatchers.IO) {
                LocalSocketBridge(SOCKET_NAME).also {
                    // A pump that dies means the link is gone: report it instead of
                    // leaving the native client blocked on a dead socket.
                    it.onBridgeLost = { cause ->
                        onTransportGone(cause?.message, closeBridge = false)
                    }
                    it.start(input, output)
                }
            }
            connectingBridge.set(freshBridge)

            val openLog = withContext(Dispatchers.IO) {
                Pm3Native.nativeOpen(PORT)
            }

            if (abortRequested) error(applicationContext.getString(R.string.connect_cancelled))
            if (!Pm3Native.nativeIsOpen()) {
                val message = decorateError(
                    openLog.ifBlank {
                        applicationContext.getString(R.string.connect_client_open_failed)
                    },
                    transport,
                )
                connectLogFlow.value = message
                stateFlow.value = Pm3ConnectionState.DISCONNECTED
                transportFlow.value = null
                return@withLock message
            }

            // Atomically check abortRequested and publish ownership + CONNECTED
            // so a concurrent onTransportGone()/abortNow() can never leave a
            // zombie CONNECTED state after tearing down the link.
            val published = synchronized(stateLock) {
                if (abortRequested) {
                    false
                } else {
                    connectingBridge.set(null)
                    connectingPort.set(null)
                    bridge.set(freshBridge)
                    openedPort.set(freshPort)
                    transportFlow.value = transport
                    connectLogFlow.value = openLog
                    stateFlow.value = Pm3ConnectionState.CONNECTED
                    true
                }
            }
            if (!published) {
                error(applicationContext.getString(R.string.connect_cancelled))
            }
            // Ownership moved to the client; do not clean these up below.
            freshBridge = null
            freshPort = null
            openLog
        } catch (t: CancellationException) {
            // The caller was cancelled (for example the ViewModel was cleared):
            // do not turn cancellation into a connection error, but never leave
            // the UI stuck in CONNECTING.
            stateFlow.value = Pm3ConnectionState.DISCONNECTED
            transportFlow.value = null
            throw t
        } catch (t: Throwable) {
            val message = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            connectLogFlow.value = message
            stateFlow.value = Pm3ConnectionState.DISCONNECTED
            transportFlow.value = null
            message
        } finally {
            connectingBridge.compareAndSet(freshBridge, null)
            connectingPort.compareAndSet(freshPort, null)
            if (freshBridge != null || freshPort != null) {
                // Keep nativeClose(), bridge.stop() and port.close() off the
                // caller's thread and NonCancellable so cancellation never
                // skips teardown or blocks the Main thread.
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { Pm3Native.nativeClose() }
                    runCatching { freshBridge?.stop() }
                    runCatching { freshPort?.close() }
                }
            }
        }
    }

    suspend fun disconnect() = lifeCycleMutex.withLock {
        userClosing = true
        try {
            withContext(Dispatchers.IO) {
                Pm3Native.nativeClose()
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            // Cleanup still has to happen; the UI only needs a state change and
            // a hint in the connection log.
            connectLogFlow.value = t.message?.takeIf { it.isNotBlank() }
                ?: t.javaClass.simpleName
        } finally {
            val activeBridge = bridge.getAndSet(null)
            val activePort = openedPort.getAndSet(null)
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { activeBridge?.stop() }
                runCatching { activePort?.close() }
            }
            transportFlow.value = null
            stateFlow.value = Pm3ConnectionState.DISCONNECTED
            userClosing = false
        }
    }

    /**
     * Aborts an in-flight [connect] immediately (USB, Classic SPP or BLE) so
     * Stop/Disconnect never wait out a 33-second BLE or blocking SPP timeout.
     */
    fun cancelConnect() {
        val inFlightBridge: LocalSocketBridge?
        val inFlightPort: Pm3Port?
        synchronized(stateLock) {
            abortRequested = true
            inFlightBridge = connectingBridge.getAndSet(null)
            inFlightPort = connectingPort.getAndSet(null)
        }
        Pm3Native.stopRequested = true
        runCatching { Pm3Native.nativeAbort() }
        classicBluetooth.cancelConnect()
        bleBluetooth.cancelConnect()
        runCatching { inFlightBridge?.stop() }
        runCatching { inFlightPort?.close() }
    }

    /**
     * Emergency teardown: close the transport first so a native read/write
     * blocked on the link cannot keep the client alive, then release the
     * client.
     */
    fun abortNow() {
        val activeBridge: LocalSocketBridge?
        val inFlightBridge: LocalSocketBridge?
        val activePort: Pm3Port?
        val inFlightPort: Pm3Port?
        synchronized(stateLock) {
            abortRequested = true
            activeBridge = bridge.getAndSet(null)
            inFlightBridge = connectingBridge.getAndSet(null)
            activePort = openedPort.getAndSet(null)
            inFlightPort = connectingPort.getAndSet(null)
            transportFlow.value = null
            stateFlow.value = Pm3ConnectionState.DISCONNECTED
        }
        Pm3Native.stopRequested = true
        runCatching { Pm3Native.nativeAbort() }
        classicBluetooth.cancelConnect()
        bleBluetooth.cancelConnect()
        runCatching { activeBridge?.stop() }
        runCatching { inFlightBridge?.stop() }
        runCatching { activePort?.close() }
        runCatching { inFlightPort?.close() }
        runCatching { Pm3Native.nativeClose() }
    }

    /** Kept for callers that want a simple synchronous close. */
    fun closeNow() = abortNow()

    suspend fun resetResources() = lifeCycleMutex.withLock {
        check(stateFlow.value == Pm3ConnectionState.DISCONNECTED) {
            applicationContext.getString(R.string.connect_disconnect_first)
        }
        withContext(Dispatchers.IO) {
            Pm3Resources.reset(applicationContext)
            homeReady = false
        }
    }

    /**
     * Runs one console command and returns the output not delivered through
     * [onChunk]. When [onChunk] is set, a poller drains the native capture
     * buffer every [STREAM_POLL_MS] so the console updates while the command
     * is still running. Keep off the main thread and serialise calls at the UI
     * layer (the client accepts one command at a time).
     */
    suspend fun exec(cmd: String, onChunk: ((String) -> Unit)? = null): String {
        if (onChunk == null) {
            return withContext(Dispatchers.IO) { Pm3Native.nativeExec(cmd) }
        }
        return withContext(Dispatchers.IO) {
            coroutineScope {
                val poller = launch {
                    while (isActive) {
                        val chunk = Pm3Native.nativeGrab()
                        if (chunk.isNotEmpty()) onChunk(chunk)
                        val waiting = Pm3Native.nativeIsWaitingInput()
                        if (waitingInputFlow.value != waiting) {
                            waitingInputFlow.value = waiting
                        }
                        delay(STREAM_POLL_MS)
                    }
                }
                try {
                    Pm3Native.nativeExec(cmd)
                } finally {
                    waitingInputFlow.value = false
                    // The tail of the output is returned by nativeExec itself.
                    // NonCancellable ensures we always wait for the poller to
                    // exit before teardown can touch nativeClose().
                    withContext(NonCancellable) {
                        poller.cancelAndJoin()
                    }
                }
            }
        }
    }

    /** Delivers interactive input to a waiting Lua script (menu / prompt). */
    fun sendInput(line: String) {
        waitingInputFlow.value = false
        runCatching { Pm3Native.nativeSendInput(line) }
    }

    /** Asks the command in progress to stop; it completes on its own. */
    fun requestStop() {
        waitingInputFlow.value = false
        Pm3Native.stopRequested = true
        Pm3Native.nativeAbort()
    }

    private suspend fun openUsbPort(): Pm3Port {
        val device = usb.findDevice()
            ?: error(applicationContext.getString(R.string.connect_device_missing))
        val granted = withTimeoutOrNull(USB_PERMISSION_TIMEOUT_MS) {
            usb.requestPermission(device)
        }
        if (granted == null) {
            error(applicationContext.getString(R.string.connect_permission_timeout))
        }
        if (!granted) {
            error(applicationContext.getString(R.string.connect_permission_denied))
        }
        if (abortRequested) error(applicationContext.getString(R.string.connect_cancelled))
        return withContext(Dispatchers.IO) { usb.open(device) }
            ?: error(applicationContext.getString(R.string.connect_cdc_open_failed))
    }

    private suspend fun openClassicPort(address: String?): Pm3Port {
        if (address.isNullOrBlank()) {
            error(applicationContext.getString(R.string.connect_bluetooth_no_device))
        }
        if (!classicBluetooth.isSupported()) {
            error(applicationContext.getString(R.string.connect_bluetooth_unsupported))
        }
        if (!BluetoothPermissions.has(applicationContext, scan = false)) {
            error(applicationContext.getString(R.string.connect_bluetooth_permission))
        }
        if (classicBluetooth.adapterState() != BluetoothAdapterState.ON) {
            error(applicationContext.getString(R.string.connect_bluetooth_disabled))
        }
        return classicBluetooth.open(address)
    }

    private suspend fun openBlePort(address: String?): Pm3Port {
        if (address.isNullOrBlank()) {
            error(applicationContext.getString(R.string.connect_bluetooth_no_device))
        }
        if (!bleBluetooth.isSupported()) {
            error(applicationContext.getString(R.string.connect_bluetooth_unsupported))
        }
        if (!BluetoothPermissions.has(applicationContext, scan = false)) {
            error(applicationContext.getString(R.string.connect_bluetooth_permission))
        }
        if (bleBluetooth.adapterState() != BluetoothAdapterState.ON) {
            error(applicationContext.getString(R.string.connect_bluetooth_disabled))
        }
        return bleBluetooth.open(address)
    }

    /** Adds the firmware/build hint that explains a Bluetooth handshake failure. */
    private fun decorateError(message: String, transport: Pm3Transport): String {
        val hint = when (transport) {
            Pm3Transport.USB -> null
            Pm3Transport.BT_CLASSIC ->
                applicationContext.getString(R.string.connect_bt_firmware_hint)
            Pm3Transport.BT_LE ->
                applicationContext.getString(R.string.connect_ble_firmware_hint)
        } ?: return message
        return when {
            message.isBlank() -> hint
            message.contains(hint) -> message
            else -> "$message\n$hint"
        }
    }

    private suspend fun prepareHome() {
        if (homeReady) {
            return
        }
        withContext(Dispatchers.IO) {
            Pm3Resources.ensure(applicationContext)
            val initialized = Pm3Native.nativeInit(
                Pm3Resources.home(applicationContext).absolutePath,
            )
            check(initialized) {
                applicationContext.getString(R.string.connect_native_init_failed)
            }
        }
        homeReady = true
    }
}
