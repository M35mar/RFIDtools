// JNI bridge to the Proxmark3 client (RfidResearchGroup/proxmark3, iceman fork).
//
// The client is compiled into this same shared library, so there is no separate
// process, no PTY and no Termux involved: commands are dispatched directly
// through pm3_console() and their output is captured with the client's own
// "grabber" (see ui.c).
//
// Where pm3_open() (the upstream entry point) calls exit() when no device is
// found, this open() sequence reports the failure instead: killing the app
// process is not an acceptable error mode.
//
// All console output crosses JNI as raw UTF-8 byte arrays (jbyteArray) and is
// decoded in Kotlin with Charsets.UTF_8, preserving 4-byte UTF-8 (emojis) and
// avoiding ART's strict Modified-UTF-8 aborts in NewStringUTF().
//
// SPDX-License-Identifier: GPL-3.0-or-later

#include <jni.h>
#include <limits.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "comms.h"
#include "pm3.h"
#include "preferences.h"
#include "proxmark3.h"
#include "usart_defs.h"
#include "ui.h"

// Lock ordering: always acquire g_api_lock BEFORE g_grab_state_lock.
// The client is not thread-safe for command dispatch; serialise everything.
static pthread_mutex_t g_api_lock = PTHREAD_MUTEX_INITIALIZER;
// Guards g_jni_open and grabber teardown against concurrent streaming grabs.
static pthread_mutex_t g_grab_state_lock = PTHREAD_MUTEX_INITIALIZER;
// JNI-owned open state updated only under g_grab_state_lock so native_is_open()
// and native_grab() never race with OpenProxmark()/CloseProxmark().
static bool g_jni_open = false;

// Route client output of the call in progress into the grabber, so it can be
// returned to Java instead of being printed to stdout (which goes nowhere).
static void grab_arm(uint8_t *previous) {
    *previous = g_printAndLog;
    g_printAndLog |= PRINTANDLOG_GRAB;
    g_printAndLog &= (uint8_t) ~PRINTANDLOG_PRINT;
}

static void throw_oom(JNIEnv *env, const char *message) {
    if ((*env)->ExceptionCheck(env)) {
        return;
    }
    jclass oom = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
    if (oom != NULL) {
        (*env)->ThrowNew(env, oom, message);
        (*env)->DeleteLocalRef(env, oom);
    }
}

static jbyteArray empty_bytes(JNIEnv *env) {
    return (*env)->NewByteArray(env, 0);
}

// Takes ownership of a grabber copy and returns its raw UTF-8 bytes.
static jbyteArray grab_to_bytes(JNIEnv *env, char *text) {
    if (text == NULL) {
        return empty_bytes(env);
    }
    size_t len = strlen(text);
    if (len > (size_t) INT32_MAX) {
        len = (size_t) INT32_MAX;
    }
    jbyteArray arr = (*env)->NewByteArray(env, (jsize) len);
    if (arr != NULL && len > 0) {
        (*env)->SetByteArrayRegion(env, arr, 0, (jsize) len, (const jbyte *) text);
    }
    free(text);
    return arr;
}

// Called once, before anything that touches $HOME (preferences, resources,
// dumps): pm3 derives the user directory from $HOME, which is unset on Android.
static jboolean native_init(JNIEnv *env, __attribute__((unused)) jclass clazz, jstring home) {
    const char *home_chars = (*env)->GetStringUTFChars(env, home, NULL);
    if (home_chars == NULL) {
        return JNI_FALSE;
    }
    pthread_mutex_lock(&g_api_lock);
    int rc = setenv("HOME", home_chars, 1);
    pthread_mutex_unlock(&g_api_lock);
    (*env)->ReleaseStringUTFChars(env, home, home_chars);
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}

// Mirrors pm3_open() (client/src/pm3.c) but reports failure as a status.
static jbyteArray native_open(JNIEnv *env, __attribute__((unused)) jclass clazz, jstring port) {
    const char *port_name = (*env)->GetStringUTFChars(env, port, NULL);
    if (port_name == NULL) {
        return NULL;
    }

    pthread_mutex_lock(&g_api_lock);

    // Re-entry guard: never leak an already-open session if nativeOpen is
    // called twice without an intervening nativeClose.
    if (g_session.pm3_present) {
        pthread_mutex_lock(&g_grab_state_lock);
        g_jni_open = false;
        pm3_close(g_session.current_device);
        free_grabber();
        pthread_mutex_unlock(&g_grab_state_lock);
    }

    pm3_user_interrupt_set(false);
    pm3_input_cancel();

    uint8_t previous;
    grab_arm(&previous);
    pm3_init();
    preferences_load();
    // Enable ANSI colour emission so the Android console receives the same
    // token-level colours as the desktop Proxmark3 terminal.
    g_session.supports_colors = true;
    OpenProxmark(&g_session.current_device, port_name, false, 20, false, USART_BAUD_RATE);
    if (g_session.pm3_present && TestProxmark(g_session.current_device) != PM3_SUCCESS) {
        CloseProxmark(g_session.current_device);
    }
    g_printAndLog = previous;
    char *captured = grabber_take_all();

    pthread_mutex_lock(&g_grab_state_lock);
    g_jni_open = g_session.pm3_present;
    pthread_mutex_unlock(&g_grab_state_lock);

    pthread_mutex_unlock(&g_api_lock);

    (*env)->ReleaseStringUTFChars(env, port, port_name);
    return grab_to_bytes(env, captured);
}

static void native_close(JNIEnv *env, __attribute__((unused)) jclass clazz) {
    (void) env;
    // Wake any Lua script blocked in io.read() BEFORE acquiring g_api_lock:
    // pm3_input_read_line() holds g_api_lock while waiting on g_input_cond and
    // only exits its loop when pm3_user_interrupt_get() is true.
    pm3_user_interrupt_set(true);
    pm3_input_cancel();

    pthread_mutex_lock(&g_api_lock);
    pthread_mutex_lock(&g_grab_state_lock);
    g_jni_open = false;
    if (g_session.pm3_present) {
        pm3_close(g_session.current_device);
    }
    free_grabber();
    pthread_mutex_unlock(&g_grab_state_lock);
    pthread_mutex_unlock(&g_api_lock);
}

static jboolean native_is_open(JNIEnv *env, __attribute__((unused)) jclass clazz) {
    (void) env;
    pthread_mutex_lock(&g_grab_state_lock);
    jboolean open = g_jni_open ? JNI_TRUE : JNI_FALSE;
    pthread_mutex_unlock(&g_grab_state_lock);
    return open;
}

// Clears a previous stop request at command acceptance time (before the stop
// window opens), so a stop pressed while the command is starting is never lost.
static void native_reset_stop(JNIEnv *env, __attribute__((unused)) jclass clazz) {
    (void) env;
    pm3_user_interrupt_set(false);
    pm3_input_cancel();
}

// Run one client command and return everything it printed. Blocks for as long
// as the command runs, so callers must invoke it off the main thread.
static jbyteArray native_exec(JNIEnv *env, __attribute__((unused)) jclass clazz, jstring cmd) {
    const char *cmd_chars = (*env)->GetStringUTFChars(env, cmd, NULL);
    if (cmd_chars == NULL) {
        return NULL;
    }
    char *cmd_copy = strdup(cmd_chars);
    (*env)->ReleaseStringUTFChars(env, cmd, cmd_chars);
    if (cmd_copy == NULL) {
        throw_oom(env, "native_exec: strdup failed");
        return NULL;
    }

    pthread_mutex_lock(&g_api_lock);
    if (!g_session.pm3_present || pm3_user_interrupt_get()) {
        pthread_mutex_unlock(&g_api_lock);
        free(cmd_copy);
        return empty_bytes(env);
    }
    g_session.supports_colors = true;
    pm3_console(g_session.current_device, cmd_copy, true, true);
    char *captured = grabber_take_all();
    pthread_mutex_unlock(&g_api_lock);

    free(cmd_copy);
    return grab_to_bytes(env, captured);
}

// Drops the output accumulated so far, so the UI can stream it while the
// command is still running. Safe to call from another thread.
static jbyteArray native_grab(JNIEnv *env, __attribute__((unused)) jclass clazz) {
    pthread_mutex_lock(&g_grab_state_lock);
    char *chunk = g_jni_open ? grabber_take_copy() : NULL;
    pthread_mutex_unlock(&g_grab_state_lock);
    return grab_to_bytes(env, chunk);
}

// True while a running Lua script is blocked inside io.read() awaiting input.
static jboolean native_is_waiting_input(JNIEnv *env, __attribute__((unused)) jclass clazz) {
    (void) env;
    return pm3_input_is_waiting() ? JNI_TRUE : JNI_FALSE;
}

// Delivers a line typed by the user in the console to a waiting Lua script.
static void native_send_input(JNIEnv *env, __attribute__((unused)) jclass clazz, jstring input) {
    const char *chars = input != NULL ? (*env)->GetStringUTFChars(env, input, NULL) : NULL;
    if (input != NULL && chars == NULL) {
        return; // OutOfMemoryError pending on env.
    }
    pm3_input_provide(chars != NULL ? chars : "");
    if (chars != NULL) {
        (*env)->ReleaseStringUTFChars(env, input, chars);
    }
}

// Asks the command in progress to stop: long loops poll pm3_user_interrupt_get(),
// Lua scripts hit the debug hook and any blocked io.read() wakes immediately.
static void native_abort(JNIEnv *env, __attribute__((unused)) jclass clazz) {
    (void) env;
    pm3_user_interrupt_set(true);
    pm3_input_cancel();
}

static JNINativeMethod methods[] = {
    {"nativeInit",           "(Ljava/lang/String;)Z",  (void *) native_init},
    {"nativeOpenBytes",      "(Ljava/lang/String;)[B", (void *) native_open},
    {"nativeClose",          "()V",                    (void *) native_close},
    {"nativeIsOpen",         "()Z",                    (void *) native_is_open},
    {"nativeResetStop",      "()V",                    (void *) native_reset_stop},
    {"nativeExecBytes",      "(Ljava/lang/String;)[B", (void *) native_exec},
    {"nativeGrabBytes",      "()[B",                   (void *) native_grab},
    {"nativeIsWaitingInput", "()Z",                    (void *) native_is_waiting_input},
    {"nativeSendInput",      "(Ljava/lang/String;)V",  (void *) native_send_input},
    {"nativeAbort",          "()V",                    (void *) native_abort},
};

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) reserved;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    jclass clazz = (*env)->FindClass(env, "com/farmacia/pm3android/pm3/Pm3Native");
    if (clazz == NULL) {
        return JNI_ERR;
    }
    if ((*env)->RegisterNatives(env, clazz, methods,
                                sizeof(methods) / sizeof(methods[0])) != JNI_OK) {
        (*env)->DeleteLocalRef(env, clazz);
        return JNI_ERR;
    }
    (*env)->DeleteLocalRef(env, clazz);
    return JNI_VERSION_1_6;
}
