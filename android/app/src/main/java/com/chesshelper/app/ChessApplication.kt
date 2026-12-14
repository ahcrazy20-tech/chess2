package com.chesshelper.app

import android.app.Application
import android.util.Log

/**
 * Application class: initializes runtime protection monitoring.
 */
class ChessApplication : Application() {
    override fun onCreate() {
        super.onCreate()

        // Start runtime protection monitoring
        RuntimeProtection.startMonitoring(this) { violation ->
            Log.w("RuntimeProtection", "Tamper detected: $violation")
            // Non-blocking: just log. Could send to telemetry or disable features.
        }
    }

    override fun onTerminate() {
        RuntimeProtection.stopMonitoring()
        super.onTerminate()
    }
}
