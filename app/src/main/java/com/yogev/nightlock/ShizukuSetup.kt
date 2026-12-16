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
    fun exec(vararg cmd: String): Pair<Int, String> = runner(cmd)

    /** Swappable in tests. */
    internal var runner: (Array<out String>) -> Pair<Int, String> = ::shizukuExec

    private fun shizukuExec(cmd: Array<out String>): Pair<Int, String> {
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

    /**
     * Runs set-device-owner. If accounts block it, that may be Android's cached answer: it re-checks
     * only when an account is added or removed, one check at a time, dropping extra requests, and each
     * check asks every account's app a question that a misbehaving app (WhatsApp does this) never
     * answers, costing 30 s per question. So: stop third-party apps that own accounts (a force-stopped
     * app can't wake up and re-add its account), wait until no such question is pending, trigger a
     * fresh check with [RefreshAuthenticatorService.nudge], and retry, for up to [retryWindowMs].
     */
    fun setDeviceOwner(ctx: Context): Pair<Int, String> {
        fun attempt(): Pair<Int, String> {
            runCatching { RefreshAuthenticatorService.removeLeftovers(ctx) }
            return exec("dpm", "set-device-owner", "${ctx.packageName}/.AdminReceiver")
        }
        fun accountsProblem(r: Pair<Int, String>) = r.first != 0 && r.second.contains("account", true)
        // After the cache is refreshed, a remaining account shows up as a bare "Can't set package".
        fun blocked(r: Pair<Int, String>) = accountsProblem(r) || (r.first != 0 && r.second.contains("Can't set package"))
        var r = attempt()
        if (!blocked(r)) return r
        runCatching { stopAccountApps(ctx) }
        val deadline = System.currentTimeMillis() + retryWindowMs
        while (blocked(r) && System.currentTimeMillis() < deadline) {
            val dump = runCatching { exec("dumpsys", "account").second }.getOrDefault("")
            if (checkPending(dump)) { Thread.sleep(retryPauseMs); continue }
            runCatching { nudge(ctx) }
            Thread.sleep(retryPauseMs)
            // Wait for the check we just triggered to finish before trying.
            while (checkPending(runCatching { exec("dumpsys", "account").second }.getOrDefault("")) &&
                System.currentTimeMillis() < deadline) Thread.sleep(retryPauseMs)
            r = attempt()
        }
        if (!blocked(r)) return r
        // Say which accounts Android still counts, measured now (before anything paused is turned back on).
        val still = runCatching { accounts() }.getOrNull()
        return r.first to STILL_VISIBLE + (still?.let(::describe) ?: "couldn't list them")
    }

    /** True while Android's account check is still waiting for some app to answer (see `dumpsys account`). */
    internal fun checkPending(dump: String) =
        dump.lineSequence().any { it.contains("hasFeatures") && it.contains("DEVICE_OR_PROFILE_OWNER") }

    /** Force-stops third-party apps that own an account type, so they can't re-add accounts meanwhile. */
    private fun stopAccountApps(ctx: Context) {
        val authRe = Regex("""ComponentInfo\{([^/}]+)/""")
        val pkgs = exec("dumpsys", "account").second.lineSequence()
            .filter { it.contains("AuthenticatorDescription") }
            .mapNotNull { authRe.find(it)?.groupValues?.get(1) }
            .filter { it != ctx.packageName && !it.startsWith("com.google.") && !it.startsWith("com.android.") && it != "android" }
            .toSet()
        pkgs.forEach { exec("am", "force-stop", it) }
    }

    /** How long activation keeps retrying while Android re-checks accounts. Swappable in tests. */
    internal var retryWindowMs = 180_000L
    internal var retryPauseMs = 3_000L

    const val STILL_VISIBLE = "Android still counts these accounts:\n"

    fun describe(list: List<FoundAccount>): String =
        if (list.isEmpty()) "none that NightLock can see. Tap Copy details and send them to the developer."
        else list.joinToString("\n") { "• ${it.name} (${it.type}) · app: ${it.pkg ?: "unknown"}" + if (it.userId != 0) " · user ${it.userId}" else "" }

    /** Swappable in tests. */
    internal var nudge: (Context) -> Unit = RefreshAuthenticatorService::nudge

    /** An account Android still sees, on any user (main, dual apps, second space...). */
    data class FoundAccount(val userId: Int, val userName: String, val name: String, val type: String, val pkg: String?)

    const val GMS = "com.google.android.gms"

    /** Apps whose accounts must be removed in Settings. Google Play services is handled by [setDeviceOwnerPausingGoogle]. */
    val CORE_PACKAGES = setOf("android", "com.android.settings", "com.android.phone")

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

    fun restore(userId: Int, pkg: String) = exec("pm", "enable", "--user", "$userId", pkg)

    /**
     * Activates with Google accounts in place: turns Google Play services off on [users] (which hides
     * its accounts from Android's check without deleting them, since the app stays installed), runs
     * set-device-owner, and always turns everything back on. Any other Google app that still owns
     * accounts once Play services is off gets paused the same way. If NightLock dies midway,
     * [Store.paused] makes [restorePaused] run on the next start.
     */
    fun setDeviceOwnerPausingGoogle(ctx: Context, store: Store, users: Set<Int>): Pair<Int, String> {
        try {
            for (u in users) {
                val r = pause(store, u, GMS)
                if (r.first != 0) return r.first to "Couldn't turn off Google Play services: ${r.second}"
            }
            waitForAuthenticatorGone(GMS)
            // Another Google app may own (or take over) Google account types. Pause those too.
            repeat(2) {
                val extra = runCatching { accounts() }.getOrDefault(emptyList())
                    .filter { val p = it.pkg; p != null && p.startsWith("com.google.") && "${it.userId}:$p" !in store.paused }
                    .map { it.userId to it.pkg!! }.toSet()
                if (extra.isEmpty()) return@repeat
                extra.forEach { (u, p) -> pause(store, u, p) }
                extra.map { it.second }.toSet().forEach(::waitForAuthenticatorGone)
            }
            return setDeviceOwner(ctx)
        } finally {
            restorePaused(store)
        }
    }

    private fun pause(store: Store, userId: Int, pkg: String): Pair<Int, String> {
        store.paused = store.paused + "$userId:$pkg"
        return exec("pm", "disable-user", "--user", "$userId", pkg)
    }

    /** AccountManager drops an app's authenticator after the package-changed broadcast; wait for it. */
    private fun waitForAuthenticatorGone(pkg: String) {
        val deadline = System.currentTimeMillis() + 30_000
        while (exec("dumpsys", "account").second.contains("ComponentInfo{$pkg/") &&
            System.currentTimeMillis() < deadline) Thread.sleep(500)
    }

    /** Turns back on everything paused for activation. Returns true when nothing is left off. */
    fun restorePaused(store: Store): Boolean {
        store.paused = store.paused.filter { e ->
            val (u, p) = e.split(':', limit = 2)
            runCatching { exec("pm", "enable", "--user", u, p).first != 0 }.getOrDefault(true)
        }.toSet()
        return store.paused.isEmpty()
    }

    /** On app start: if a previous activation was interrupted, turn paused apps back on once Shizuku is up. */
    fun restorePausedWhenPossible(ctx: Context) {
        if (Store(ctx).paused.isEmpty()) return
        Shizuku.addBinderReceivedListenerSticky {
            if (state() == State.READY) Thread { restorePaused(Store(ctx)) }.start()
        }
    }

    /**
     * A report for debugging activation, with account names hidden: accounts and authenticators per
     * user, users, disabled apps, and recent DevicePolicyManager / AccountManager log lines.
     */
    fun diagnostics(ctx: Context): String = buildString {
        fun section(title: String, vararg cmd: String) {
            appendLine("== $title")
            appendLine(runCatching { exec(*cmd).second }.getOrElse { "failed: $it" }.trim())
            appendLine()
        }
        appendLine("NightLock ${runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()} · " +
            "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MODEL}")
        appendLine("NightLock setup accounts present: " +
            runCatching { android.accounts.AccountManager.get(ctx).getAccountsByType(RefreshAuthenticatorService.TYPE).size }.getOrElse { "? $it" })
        appendLine()
        section("users", "pm", "list", "users")
        section("disabled packages", "pm", "list", "packages", "-d")
        section("device owner", "dpm", "list-owners")
        appendLine("== dumpsys account (names hidden)")
        appendLine(runCatching { redact(exec("dumpsys", "account").second) }.getOrElse { "failed: $it" })
        appendLine()
        appendLine("== log")
        appendLine(runCatching {
            exec("logcat", "-d", "-v", "time", "-t", "3000").second.lineSequence()
                .filter { l -> listOf("DevicePolicy", "AccountManager", "Accounts", "device owner", "set-device-owner")
                    .any { l.contains(it, true) } }
                .toList().takeLast(150).joinToString("\n").let(::redact)
        }.getOrElse { "failed: $it" })
    }

    /** Hides account names (emails, phone numbers) in a dump. */
    fun redact(text: String): String = text
        .replace(Regex("""name=[^,}]*"""), "name=…")
        .replace(Regex("""[\w.+-]+@[\w-]+(\.[\w-]+)+"""), "…@…")
}
