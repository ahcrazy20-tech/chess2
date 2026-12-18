package com.chesshelper.app.family

import android.content.Context
import com.chesshelper.app.engine.UciEngine
import java.io.File
import java.io.FileOutputStream

/**
 * Starts one shared on-device Stockfish for the family game and the review screen.
 *
 * Android 10+ refuses to execute files written to the app's data folder, so the preferred
 * location is the native library folder: ship the binary as
 * `app/src/main/jniLibs/arm64-v8a/libstockfish.so` (see BUILD-ANDROID.md). As a fallback the
 * older `assets/stockfish` copy is tried, which works on older Android versions.
 */
object EngineProvider {
    @Volatile private var engine: UciEngine? = null

    @Synchronized
    fun get(context: Context): UciEngine {
        engine?.let { return it }
        val app = context.applicationContext
        val native = File(app.applicationInfo.nativeLibraryDir, "libstockfish.so")
        val bin = if (native.exists()) native else copyFromAssets(app)
            ?: throw IllegalStateException("Stockfish is not bundled. Add jniLibs/arm64-v8a/libstockfish.so (see BUILD-ANDROID.md).")
        val proc = ProcessBuilder(bin.absolutePath).redirectErrorStream(true).start()
        return UciEngine(proc).also { engine = it }
    }

    private fun copyFromAssets(context: Context): File? = try {
        val out = File(context.filesDir, "stockfish")
        if (!out.exists()) {
            context.assets.open("stockfish").use { input -> FileOutputStream(out).use { input.copyTo(it) } }
        }
        out.setExecutable(true, false)
        out
    } catch (e: Exception) { null }

    @Synchronized
    fun shutdown() {
        engine?.close(); engine = null
    }
}
