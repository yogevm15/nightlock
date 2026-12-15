package com.yogev.nightlock

import android.content.Context
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess

/**
 * Makes NightLock the device owner without a computer, by running
 * `dpm set-device-owner` through Shizuku (which runs commands as the adb shell user).
 */
object ShizukuSetup {
    const val REQ = 4242

    enum class State { NOT_RUNNING, NO_PERMISSION, READY }

    fun state(): State = when {
        !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> State.NOT_RUNNING
        Shizuku.isPreV11() -> State.NOT_RUNNING
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> State.NO_PERMISSION
        else -> State.READY
    }

    fun requestPermission() = Shizuku.requestPermission(REQ)

    /** Runs a shell command as the Shizuku user. Returns exit code + combined output. Call off the main thread. */
    fun exec(vararg cmd: String): Pair<Int, String> {
        // newProcess is private in API 13 but stable; this is the commonly used way to call it.
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        ).apply { isAccessible = true }
        val p = m.invoke(null, arrayOf(*cmd), null, null) as ShizukuRemoteProcess
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        val code = p.waitFor()
        return code to (out + err).trim()
    }

    fun setDeviceOwner(ctx: Context): Pair<Int, String> =
        exec("dpm", "set-device-owner", "${ctx.packageName}/.AdminReceiver")
}
