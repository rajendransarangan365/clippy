package com.clipbridge.app

import android.app.Application
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Records any uncaught exception to internal storage (never sent over internet)
 * so MainActivity can display the exact stack trace if an OEM ROM triggers a crash.
 */
class ClipyApp : Application() {
    companion object {
        const val CRASH_FILE = "last_crash.txt"
    }

    override fun onCreate() {
        super.onCreate()
        RecentClipStore.init(this)
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                File(filesDir, CRASH_FILE).writeText(sw.toString().take(8000))
            } catch (_: Throwable) {}
            prev?.uncaughtException(thread, throwable)
        }
    }
}
