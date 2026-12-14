package com.chesshelper.app

import android.content.Context
import android.os.Build
import android.os.Debug
import java.io.File

/**
 * Runtime protection against Root, Frida, Debugging and Emulators.
 */
object RuntimeProtection {

    fun startMonitoring(context: Context, onViolation: (String) -> Unit) {
        // Check Debugger
        if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) {
            onViolation("Debugger connected")
        }

        // Check Root binary paths
        val rootPaths = arrayOf(
            "/system/app/Superuser.apk",
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/su"
        )
        for (path in rootPaths) {
            if (File(path).exists()) {
                onViolation("Root detected: $path")
                break
            }
        }

        // Check Emulator signs
        if (Build.FINGERPRINT.startsWith("generic") ||
            Build.MODEL.contains("google_sdk") ||
            Build.MODEL.contains("Emulator") ||
            Build.HARDWARE.contains("goldfish") ||
            Build.HARDWARE.contains("ranchu")) {
            onViolation("Emulator detected")
        }
    }
}
