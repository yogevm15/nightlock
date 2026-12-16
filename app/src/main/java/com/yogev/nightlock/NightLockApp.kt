package com.yogev.nightlock

import android.app.Application
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/** Saves the stack trace of any crash so the app can show it (and you can share it) on the next launch. */
class NightLockApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val info = packageManager.getPackageInfo(packageName, 0)
                crashFile(this).writeText(
                    "NightLock ${info.versionName} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\nThread: ${thread.name}\n\n$sw"
                )
            } catch (_: Throwable) {}
            previous?.uncaughtException(thread, e)
        }
        runCatching { ShizukuSetup.restorePausedWhenPossible(this) }
    }

    companion object {
        fun crashFile(ctx: android.content.Context) =
            File(ctx.createDeviceProtectedStorageContext().filesDir, "last_crash.txt")
    }
}
