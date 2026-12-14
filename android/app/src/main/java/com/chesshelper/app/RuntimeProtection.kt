package com.chesshelper.app

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Debug
import android.util.Base64
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Runtime protection: detects root, debuggers, Frida, emulators, signature tampering.
 * Non-blocking by default — calls callback with violation type.
 */
object RuntimeProtection {
    private const val TAG = "RuntimeProtection"
    private var monitorExecutor: ScheduledExecutorService? = null
    private var expectedSignatureHash: String? = null

    /**
     * Start periodic monitoring.
     * @param context Application context
     * @param onViolation Callback with violation description (non-blocking)
     */
    fun startMonitoring(context: Context, onViolation: (String) -> Unit) {
        // Compute expected signature hash once
        expectedSignatureHash = computeSignatureHash(context)

        monitorExecutor = Executors.newSingleThreadScheduledExecutor()
        monitorExecutor!!.scheduleAtFixedRate({
            try {
                val violations = mutableListOf<String>()

                if (isRooted(context)) violations.add("root")
                if (isDebuggerAttached()) violations.add("debugger")
                if (isFridaPresent()) violations.add("frida")
                if (isEmulator()) violations.add("emulator")
                if (isSignatureTampered(context)) violations.add("signature")
                if (isXposedPresent()) violations.add("xposed")

                if (violations.isNotEmpty()) {
                    onViolation(violations.joinToString(", "))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Monitoring error", e)
            }
        }, 5, 30, TimeUnit.SECONDS) // Initial delay 5s, then every 30s
    }

    fun stopMonitoring() {
        monitorExecutor?.shutdownNow()
        monitorExecutor = null
    }

    // ===== Checks =====

    private fun isRooted(context: Context): Boolean {
        // 1. Check for su binary in common locations
        val suPaths = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/system/sbin/su",
            "/vendor/bin/su",
            "/su/bin/su",
            "/magisk/.core/bin/su"
        )
        for (path in suPaths) {
            if (File(path).exists()) return true
        }

        // 2. Check for Magisk/Zygisk mounts
        val mountPaths = listOf(
            "/magisk",
            "/sbin/.magisk",
            "/data/adb/magisk",
            "/dev/magisk"
        )
        for (path in mountPaths) {
            if (File(path).exists()) return true
        }

        // 3. Check for root management apps
        val rootPackages = listOf(
            "com.topjohnwu.magisk",
            "eu.chainfire.supersu",
            "com.koushikdutta.superuser",
            "com.noshufou.android.su",
            "com.thirdparty.superuser",
            "com.yellowes.su",
            "com.kingroot.kinguser",
            "com.kingroot.master",
            "com.kingo.root",
            "com.srs.root",
            "com.zachspong.temprootremovejb",
            "com.ramdroid.appquarantine"
        )
        val pm = context.packageManager
        for (pkg in rootPackages) {
            try {
                pm.getPackageInfo(pkg, 0)
                return true
            } catch (_: PackageManager.NameNotFoundException) {}
        }

        // 4. Check if we can execute su
        try {
            val process = Runtime.getRuntime().exec("which su")
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val line = reader.readLine()
            if (line != null && line.isNotBlank()) return true
        } catch (_: Exception) {}

        // 5. Check for test-keys build tag (often indicates rooted/custom ROM)
        if (Build.TAGS.contains("test-keys")) return true

        return false
    }

    private fun isDebuggerAttached(): Boolean {
        return Debug.isDebuggerConnected()
    }

    private fun isFridaPresent(): Boolean {
        // 1. Check for Frida server port (default 27042)
        try {
            val serverSocket = java.net.ServerSocket(27042)
            serverSocket.close()
        } catch (_: Exception) {
            return true // Port in use, likely Frida
        }

        // 2. Check for Frida-related files/paths
        val fridaPaths = listOf(
            "/data/local/tmp/frida-server",
            "/data/local/tmp/frida",
            "/data/local/frida",
            "/system/bin/frida-server",
            "/system/xbin/frida-server"
        )
        for (path in fridaPaths) {
            if (File(path).exists()) return true
        }

        // 3. Check for Frida agent in loaded libraries
        try {
            val maps = File("/proc/self/maps").readText()
            if (maps.contains("frida") || maps.contains("linjector") || maps.contains("gum-js-loop")) {
                return true
            }
        } catch (_: Exception) {}

        // 4. Check for Frida-related system properties
        val fridaProps = listOf("frida", "gum", "linjector")
        for (prop in fridaProps) {
            try {
                val value = System.getProperty(prop)
                if (value != null && value.isNotBlank()) return true
            } catch (_: Exception) {}
        }

        return false
    }

    private fun isEmulator(): Boolean {
        // Check build properties
        val emulatorProps = listOf(
            Build.FINGERPRINT.toLowerCase(),
            Build.MODEL.toLowerCase(),
            Build.MANUFACTURER.toLowerCase(),
            Build.BRAND.toLowerCase(),
            Build.HARDWARE.toLowerCase(),
            Build.PRODUCT.toLowerCase(),
            Build.DEVICE.toLowerCase()
        )
        val emulatorKeywords = listOf(
            "generic", "emulator", "vbox", "virtualbox", "vmware",
            "qemu", "genymotion", "andy", "nox", "bluestacks",
            "ldplayer", "memu", "tianchi", "droid4x", "windroy"
        )
        for (prop in emulatorProps) {
            for (kw in emulatorKeywords) {
                if (prop.contains(kw)) return true
            }
        }

        // Check for emulator-specific files
        val emulatorFiles = listOf(
            "/sys/qemu_trace",
            "/system/bin/qemu-props",
            "/dev/qemu_pipe",
            "/dev/socket/qemud",
            "/system/lib/libc_malloc_debug_qemu.so"
        )
        for (file in emulatorFiles) {
            if (File(file).exists()) return true
        }

        // Check phone number (emulators often have null or 15555215554)
        try {
            val telephony = context?.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
            val line1Number = telephony?.line1Number
            if (line1Number != null && (line1Number == "15555215554" || line1Number.isEmpty())) {
                return true
            }
        } catch (_: Exception) {}

        return false
    }

    private fun isSignatureTampered(context: Context): Boolean {
        val currentHash = computeSignatureHash(context)
        return currentHash != null && expectedSignatureHash != null && currentHash != expectedSignatureHash
    }

    private fun computeSignatureHash(context: Context): String? {
        try {
            val packageInfo = context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNATURES
            )
            for (signature in packageInfo.signatures) {
                val md = MessageDigest.getInstance("SHA-256")
                md.update(signature.toByteArray())
                return Base64.encodeToString(md.digest(), Base64.NO_WRAP)
            }
        } catch (_: Exception) {}
        return null
    }

    private fun isXposedPresent(): Boolean {
        // Check for Xposed framework
        val xposedPaths = listOf(
            "/data/data/de.robv.android.xposed.installer",
            "/system/framework/XposedBridge.jar",
            "/system/bin/app_process_xposed",
            "/system/lib/libxposed_art.so",
            "/system/lib64/libxposed_art.so"
        )
        for (path in xposedPaths) {
            if (File(path).exists()) return true
        }

        // Check for Xposed in loaded classes
        try {
            Class.forName("de.robv.android.xposed.XposedBridge")
            return true
        } catch (_: ClassNotFoundException) {}

        return false
    }

    companion object {
        @Suppress("UNUSED_PARAMETER")
        private var context: Context? = null
            @JvmStatic set(value) { context = value }
    }
}
