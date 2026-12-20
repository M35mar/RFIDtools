// Kotlin entry points matching the JNI functions in
// core/pm3/src/main/cpp/pm3_jni.c (registered with RegisterNatives).
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.pm3

object Pm3Native {

    init {
        System.loadLibrary("pm3android")
    }

    /** Must run once, before the first open: fixes up $HOME for the client. */
    external fun nativeInit(home: String): Boolean

    /**
     * Connects and handshakes with the PM3; returns everything the client
     * printed (including failure hints). Blocking, call off the main thread.
     */
    private external fun nativeOpenBytes(port: String): ByteArray

    fun nativeOpen(port: String): String = String(nativeOpenBytes(port), Charsets.UTF_8)

    /** Closes the port and the client communication thread. */
    external fun nativeClose()

    external fun nativeIsOpen(): Boolean

    /** Clears the native stop flag at command acceptance time. */
    external fun nativeResetStop()

    /**
     * Runs one client command and returns its captured console output.
     * Blocks until the command completes, so it must be called off the main
     * thread; calls are serialised on the native side.
     */
    private external fun nativeExecBytes(cmd: String): ByteArray

    fun nativeExec(cmd: String): String = String(nativeExecBytes(cmd), Charsets.UTF_8)

    /**
     * Returns the console output produced since the last call. Safe to call
     * from another thread while [nativeExec] is still running.
     */
    private external fun nativeGrabBytes(): ByteArray

    fun nativeGrab(): String = String(nativeGrabBytes(), Charsets.UTF_8)

    /** True while a running Lua script is blocked inside io.read() awaiting input. */
    external fun nativeIsWaitingInput(): Boolean

    /** Delivers one line of console input to a waiting Lua script. */
    external fun nativeSendInput(input: String)

    /** Asks the command in progress to stop (cooperative, best effort). */
    external fun nativeAbort()

    /**
     * Clears both the Python and native stop flags once when a new command is
     * accepted, before its stop window opens.
     */
    fun resetStop() {
        stopRequested = false
        runCatching { nativeResetStop() }
    }

    /**
     * True when the user asked to stop. The Python bridge polls this between
     * script statements; native code uses its own flag.
     */
    @Volatile
    var stopRequested: Boolean = false
}
