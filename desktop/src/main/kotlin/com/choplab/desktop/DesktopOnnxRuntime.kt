package com.choplab.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Kernel32Util

/** Run before any ORT class initializes, including direct execution of the packaged launcher. */
internal fun prepareDesktopOnnxRuntime() {
    // ORT 1DS reads GetEnvironmentVariableW on Windows and getenv elsewhere, before the
    // Java telemetry API is available. System.getenv can retain a cached startup value.
    val name = "ORT_DISABLE_TELEMETRY"
    val disabled = if (Platform.isWindows()) {
        Kernel32.INSTANCE.SetEnvironmentVariable(name, "1") && Kernel32Util.getEnvironmentVariable(name) == "1"
    } else {
        val process = Native.load(Platform.C_LIBRARY_NAME, OrtProcessEnvironment::class.java)
        process.setenv(name, "1", 1) == 0 && process.getenv(name) == "1"
    }
    check(disabled) { "Cannot disable ONNX Runtime telemetry before initialization" }
}

internal interface OrtProcessEnvironment : Library {
    fun setenv(name: String, value: String, overwrite: Int): Int
    fun getenv(name: String): String?
}
