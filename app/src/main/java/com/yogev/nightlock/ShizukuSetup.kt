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

    /** An account Android still sees, on any user (main, dual apps, second space...). */
    data class FoundAccount(val userId: Int, val userName: String, val name: String, val type: String, val pkg: String?)

    /** Apps whose accounts must be removed in Settings, never by uninstalling the app. */
    val CORE_PACKAGES = setOf("com.google.android.gms", "android", "com.android.settings", "com.android.phone")

    /** Lists every account on every user, with the app that owns it. Call off the main thread. */
    fun accounts(): List<FoundAccount> = parseAccounts(exec("dumpsys", "account").second)

    /** Parses `dumpsys account` (format: AccountManagerService.dump / RegisteredServicesCache.dump). */
    fun parseAccounts(dump: String): List<FoundAccount> {
        val userRe = Regex("""^\s*User UserInfo\{(\d+):([^:]*):""")
        val countRe = Regex("""^\s*Accounts: (\d+)\s*$""")
        val accRe = Regex("""^\s*Account \{name=(.*), type=([^}]*)\}\s*$""")
        val authRe = Regex("""AuthenticatorDescription \{type=([^}]+)\}, ComponentInfo\{([^/}]+)/""")
        data class Raw(val user: Int, val userName: String, val name: String, val type: String)
        val raw = mutableListOf<Raw>()
        val owners = mutableMapOf<Pair<Int, String>, String>()
        var user = 0; var userName = ""; var expect = 0
        for (line in dump.lineSequence()) {
            userRe.find(line)?.let { user = it.groupValues[1].toInt(); userName = it.groupValues[2]; expect = 0; return@let }
            countRe.find(line)?.let { expect = it.groupValues[1].toInt(); return@let }
            if (expect > 0) {
                accRe.find(line)?.let { raw += Raw(user, userName, it.groupValues[1], it.groupValues[2]); expect-- }
                continue
            }
            authRe.find(line)?.let { owners[user to it.groupValues[1]] = it.groupValues[2] }
        }
        // An account whose app is disabled has no registered authenticator. Android keeps it but
        // doesn't count it (AccountManagerService only returns types with a live authenticator), so
        // skip it, but only for users whose authenticator list was actually parsed.
        val usersWithAuth = owners.keys.map { it.first }.toSet()
        return raw.filter { owners.containsKey(it.user to it.type) || it.user !in usersWithAuth }
            .map { FoundAccount(it.user, it.userName, it.name, it.type, owners[it.user to it.type]) }
    }

    /**
     * Turns [pkg] off for one user. Nothing is uninstalled and its data and accounts stay, but while
     * it's disabled its authenticator is gone so Android doesn't count its accounts. Undo with [restore].
     */
    fun removeTemporarily(userId: Int, pkg: String) = exec("pm", "disable-user", "--user", "$userId", pkg)

    /** Re-enables [pkg]. Falls back to install-existing for apps removed by NightLock 2.5 (pm uninstall -k). */
    fun restore(userId: Int, pkg: String): Pair<Int, String> {
        val r = exec("pm", "enable", "--user", "$userId", pkg)
        if (r.first == 0 && !r.second.contains("Exception", true)) return r
        return exec("cmd", "package", "install-existing", "--user", "$userId", pkg)
    }
}
