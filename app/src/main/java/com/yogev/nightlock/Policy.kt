package com.yogev.nightlock

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.IntentFilter
import android.os.Build
import android.os.UserManager
import android.telecom.TelecomManager
import android.util.Log

/** Everything that needs Device Owner privileges lives here. */
object Policy {
    private const val TAG = "NightLock"

    /** Always on while the app is device owner: stops the usual escape hatches. */
    private val PERMANENT = listOf(
        UserManager.DISALLOW_FACTORY_RESET,
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_CONFIG_DATE_TIME,
        UserManager.DISALLOW_CONFIG_LOCATION,
        UserManager.DISALLOW_ADD_USER,
        UserManager.DISALLOW_REMOVE_USER,
    )

    /** Extra restrictions only during a lock (adb stays usable during the day for updates). */
    private val LOCK_ONLY = listOfNotNull(
        // Debug builds keep adb so the emulator e2e test (e2e/run.sh) can watch the lock from outside.
        UserManager.DISALLOW_DEBUGGING_FEATURES.takeUnless { BuildConfig.DEBUG },
        UserManager.DISALLOW_USB_FILE_TRANSFER,
        UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA,
    )

    fun admin(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)
    fun dpm(ctx: Context) = ctx.getSystemService(DevicePolicyManager::class.java)!!
    fun isOwner(ctx: Context) = dpm(ctx).isDeviceOwnerApp(ctx.packageName)

    private inline fun safe(what: String, block: () -> Unit) =
        try { block() } catch (e: Exception) { Log.w(TAG, "$what failed", e) }

    /** Idempotent; called on every tick. */
    fun applyBaseline(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val a = admin(ctx)
        PERMANENT.forEach { r -> safe(r) { dpm.addUserRestriction(a, r) } }
        safe("uninstallBlocked") { dpm.setUninstallBlocked(a, ctx.packageName, true) }
        if (Build.VERSION.SDK_INT >= 30) {
            safe("autoTime") { dpm.setAutoTimeEnabled(a, true) }
            safe("autoTz") { dpm.setAutoTimeZoneEnabled(a, true) }
            safe("location") { dpm.setLocationEnabled(a, true) }
        } else {
            @Suppress("DEPRECATION")
            safe("autoTime") { dpm.setAutoTimeRequired(a, true) }
        }
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        perms += Manifest.permission.READ_PHONE_STATE // to bring up the call screen during a lock
        perms.filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.forEach { p ->
            safe(p) { dpm.setPermissionGrantState(a, ctx.packageName, p, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) }
        }
    }

    fun engageLock(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val a = admin(ctx)
        LOCK_ONLY.forEach { r -> safe(r) { dpm.addUserRestriction(a, r) } }

        val st = Store(ctx); val s = st.settings
        if (s.blockMode) {
            // Block list: the phone stays normal; Android suspends just the blocked apps ("app paused").
            undoKiosk(ctx)
            val want = blockedPackages(ctx, s)
            safe("suspend") {
                st.suspended = st.suspended + want // recorded first, so a crash can't leave an app suspended for good
                val failed = dpm.setPackagesSuspended(a, want.toTypedArray(), true).toSet()
                st.suspended = st.suspended - failed
                st.unsuspendable = failed
            }
            return
        }
        // Allow list: our app + the excluded apps the user chose, pinned with lock-task mode.
        unsuspendAll(ctx)
        // Calls and alarms always work: the phone app (and the in-call / emergency dialer screens) and the alarm
        // app may always run pinned.
        val pkgs = listOf(ctx.packageName) + allowedPackages(ctx, Store(ctx).settings) + alwaysAllowed(ctx)
        safe("lockTaskPackages") { dpm.setLockTaskPackages(a, pkgs.distinct().toTypedArray()) }
        // HOME goes back to the lock screen (it is the launcher during a lock). No recents,
        // notifications or power menu. SYSTEM_INFO keeps the clock and battery. KEYGUARD keeps the phone's
        // own PIN lock screen: without it Android turns the PIN off for as long as the lock lasts.
        safe("lockTaskFeatures") {
            // While an alarm rings, its notification (with Stop / Snooze) must be reachable: Android shows a
            // ringing alarm as a heads-up notification when the screen is on, which lock-task mode hides.
            val ringing = alarmRinging(ctx)
            dpm.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO or
                DevicePolicyManager.LOCK_TASK_FEATURE_HOME or DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD or
                (if (ringing) DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS else 0))
            safe("statusBar") { dpm.setStatusBarDisabled(a, !ringing) }
        }

        // Make the lock screen the launcher, so it's what comes up after a reboot or HOME press.
        safe("home") {
            setLockHome(ctx, true)
            val filter = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
            }
            dpm.addPersistentPreferredActivity(a, filter, lockHome(ctx))
        }
    }

    fun dialerPackage(ctx: Context): String? =
        try { ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage } catch (_: Exception) { null }

    /** Resolves [Settings.allowedApps] to real package names (the dialer token to the current phone app). */
    fun allowedPackages(ctx: Context, s: Settings): List<String> =
        s.allowedApps.mapNotNull { if (it == Settings.DIALER) dialerPackage(ctx) else it }
            .filter { it != ctx.packageName }.distinct()

    /** Never includes the phone or alarm app: calls and alarms must always work. */
    fun blockedPackages(ctx: Context, s: Settings): List<String> {
        val calls = alwaysAllowed(ctx)
        return s.blockedApps.mapNotNull { if (it == Settings.DIALER) dialerPackage(ctx) else it }
            .filter { it != ctx.packageName && it !in calls }.distinct()
    }

    /**
     * Apps that must work during every lock so you can answer calls and make emergency calls:
     * the default phone app, plus the system telephony packages that show the emergency dialer.
     */
    fun callPackages(ctx: Context): List<String> {
        val pm = ctx.packageManager
        return (listOfNotNull(dialerPackage(ctx)) + listOf("com.android.phone", "com.android.server.telecom"))
            .filter { p -> try { pm.getApplicationInfo(p, 0); true } catch (_: Exception) { false } }
            .distinct()
    }

    /** Ringing or in a call (no permission needed). */
    /**
     * Alarm apps (the clock app, Alarmy, Sleep as Android...): apps that handle Android's "set an alarm" or "show
     * alarms" requests. A ringing alarm must always be stoppable, so they're never suspended and may run pinned.
     */
    fun alarmPackages(ctx: Context): List<String> {
        val pm = ctx.packageManager
        return listOf(android.provider.AlarmClock.ACTION_SHOW_ALARMS, android.provider.AlarmClock.ACTION_SET_ALARM)
            .flatMap { action ->
                try { pm.queryIntentActivities(Intent(action), 0).map { it.activityInfo.packageName } }
                catch (_: Exception) { emptyList() }
            }
            .filter { it != ctx.packageName && it != "android" }
            .distinct()
    }

    /** Never blocked, never hidden: calls and alarms. */
    fun alwaysAllowed(ctx: Context): List<String> = (callPackages(ctx) + alarmPackages(ctx)).distinct()

    /** Stop (dismiss) or snooze the ringing alarm through the clock app, then come back to the lock screen. */
    fun alarmAction(ctx: Context, snooze: Boolean) {
        val i = if (snooze) Intent(android.provider.AlarmClock.ACTION_SNOOZE_ALARM)
                else Intent(android.provider.AlarmClock.ACTION_DISMISS_ALARM)
                    // "The next alarm": the ringing one. Without it the clock app asks which alarm to dismiss.
                    .putExtra(android.provider.AlarmClock.EXTRA_ALARM_SEARCH_MODE, android.provider.AlarmClock.ALARM_SEARCH_MODE_NEXT)
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Log.w("NightLock", "alarm action", e) }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (Enforcer.isLocked(ctx)) try {
                ctx.startActivity(Intent(ctx, LockActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            } catch (_: Exception) {}
        }, 1500)
    }

    /** An alarm is sounding right now (any app). */
    fun alarmRinging(ctx: Context): Boolean = try {
        ctx.getSystemService(android.media.AudioManager::class.java)?.activePlaybackConfigurations?.any {
            it.audioAttributes.usage == android.media.AudioAttributes.USAGE_ALARM
        } == true
    } catch (_: Exception) { false }

    fun inCall(ctx: Context): Boolean {
        val mode = ctx.getSystemService(android.media.AudioManager::class.java)?.mode ?: return false
        return mode == android.media.AudioManager.MODE_RINGTONE || mode == android.media.AudioManager.MODE_IN_CALL ||
            mode == android.media.AudioManager.MODE_CALL_SCREENING || mode == android.media.AudioManager.MODE_CALL_REDIRECT
    }

    /** During a call in a Maximum-mode lock nothing else can show the call screen (no status bar), so bring it up. */
    fun showCallScreen(ctx: Context) {
        val tm = ctx.getSystemService(TelecomManager::class.java) ?: return
        try {
            tm.showInCallScreen(false)
        } catch (e: SecurityException) {
            // No phone permission (Standard mode): open the phone app, which offers "return to call".
            dialerPackage(ctx)?.let { p ->
                ctx.packageManager.getLaunchIntentForPackage(p)?.let {
                    try { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                }
            }
        }
    }

    private fun unsuspendAll(ctx: Context) {
        val st = Store(ctx)
        val dpm = dpm(ctx); val a = admin(ctx)
        // What we recorded, plus anything the block lists name, in case the record was lost mid-suspend.
        val candidates = st.suspended + listOfNotNull(st.settings, st.pending).flatMap { blockedPackages(ctx, it) }
        val pkgs = candidates.filter { p -> try { dpm.isPackageSuspended(a, p) } catch (_: Exception) { false } }
        if (pkgs.isNotEmpty()) safe("unsuspend") { dpm.setPackagesSuspended(a, pkgs.toTypedArray(), false) }
        if (st.suspended.isNotEmpty()) st.suspended = emptySet()
    }

    private fun undoKiosk(ctx: Context) {
        val dpm = dpm(ctx); val a = admin(ctx)
        safe("statusBar") { dpm.setStatusBarDisabled(a, false) }
        safe("lockTaskPackages") { if (dpm.getLockTaskPackages(a).isNotEmpty()) dpm.setLockTaskPackages(a, arrayOf()) }
        restoreLauncher(ctx)
    }

    /** The lock screen's home-screen entry point (manifest activity-alias, off outside a lock). */
    fun lockHome(ctx: Context) = ComponentName(ctx.packageName, "com.yogev.nightlock.LockHome")

    private fun setLockHome(ctx: Context, on: Boolean) {
        val pm = ctx.packageManager
        val want = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (pm.getComponentEnabledSetting(lockHome(ctx)) != want)
            pm.setComponentEnabledSetting(lockHome(ctx), want, PackageManager.DONT_KILL_APP)
    }

    /**
     * Outside a lock NightLock must not be the home app: drop the persistent "home = lock screen" rule
     * and turn the home entry point off, so Android falls back to the phone's real launcher.
     */
    fun restoreLauncher(ctx: Context) {
        if (isOwner(ctx)) safe("home") { dpm(ctx).clearPackagePersistentPreferredActivities(admin(ctx), ctx.packageName) }
        safe("lockHome") { setLockHome(ctx, false) }
    }

    /**
     * Puts the phone fully back to normal. Idempotent, and called on every check outside a lock, so a
     * release that was interrupted (app killed, reboot, a call that threw) is always finished later.
     * An empty lock-task list makes Android unpin whatever is still pinned, even if NightLock's own
     * screen never got the chance to stop pinning itself.
     */
    fun releaseLock(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val a = admin(ctx)
        unsuspendAll(ctx)
        val um = ctx.getSystemService(UserManager::class.java)
        LOCK_ONLY.forEach { r -> safe(r) { if (um?.hasUserRestriction(r) != false) dpm.clearUserRestriction(a, r) } }
        safe("statusBar") { dpm.setStatusBarDisabled(a, false) }
        safe("lockTaskPackages") { if (dpm.getLockTaskPackages(a).isNotEmpty()) dpm.setLockTaskPackages(a, arrayOf()) }
        restoreLauncher(ctx)
    }

    /** Fully remove NightLock's control so it can be uninstalled. */
    fun removeEverything(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val a = admin(ctx)
        releaseLock(ctx)
        (PERMANENT + LOCK_ONLY).forEach { r -> safe(r) { dpm.clearUserRestriction(a, r) } }
        safe("uninstallBlocked") { dpm.setUninstallBlocked(a, ctx.packageName, false) }
        safe("lockTaskPackages") { dpm.setLockTaskPackages(a, arrayOf()) }
        @Suppress("DEPRECATION")
        safe("clearOwner") { dpm.clearDeviceOwnerApp(ctx.packageName) }
    }
}
