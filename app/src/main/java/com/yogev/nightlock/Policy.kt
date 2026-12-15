package com.yogev.nightlock

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
    private val LOCK_ONLY = listOf(
        UserManager.DISALLOW_DEBUGGING_FEATURES,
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
        perms.forEach { p ->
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
                val failed = dpm.setPackagesSuspended(a, want.toTypedArray(), true).toSet()
                st.suspended = st.suspended + (want - failed)
                st.unsuspendable = failed
            }
            return
        }
        // Allow list: our app + the excluded apps the user chose, pinned with lock-task mode.
        unsuspendAll(ctx)
        val pkgs = listOf(ctx.packageName) + allowedPackages(ctx, Store(ctx).settings)
        safe("lockTaskPackages") { dpm.setLockTaskPackages(a, pkgs.distinct().toTypedArray()) }
        // HOME goes back to the lock screen (it is the launcher during a lock). No recents,
        // notifications or power menu. SYSTEM_INFO keeps the clock and battery.
        safe("lockTaskFeatures") {
            dpm.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO or DevicePolicyManager.LOCK_TASK_FEATURE_HOME)
        }
        safe("statusBar") { dpm.setStatusBarDisabled(a, true) }

        // Make the lock screen the launcher, so it's what comes up after a reboot or HOME press.
        safe("home") {
            val filter = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
            }
            dpm.addPersistentPreferredActivity(a, filter, ComponentName(ctx, LockActivity::class.java))
        }
    }

    fun dialerPackage(ctx: Context): String? =
        try { ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage } catch (_: Exception) { null }

    /** Resolves [Settings.allowedApps] to real package names (the dialer token to the current phone app). */
    fun allowedPackages(ctx: Context, s: Settings): List<String> =
        s.allowedApps.mapNotNull { if (it == Settings.DIALER) dialerPackage(ctx) else it }
            .filter { it != ctx.packageName }.distinct()

    fun blockedPackages(ctx: Context, s: Settings): List<String> =
        s.blockedApps.mapNotNull { if (it == Settings.DIALER) dialerPackage(ctx) else it }
            .filter { it != ctx.packageName }.distinct()

    private fun unsuspendAll(ctx: Context) {
        val st = Store(ctx)
        val pkgs = st.suspended
        if (pkgs.isEmpty()) return
        safe("unsuspend") { dpm(ctx).setPackagesSuspended(admin(ctx), pkgs.toTypedArray(), false) }
        st.suspended = emptySet()
    }

    private fun undoKiosk(ctx: Context) {
        val dpm = dpm(ctx); val a = admin(ctx)
        safe("statusBar") { dpm.setStatusBarDisabled(a, false) }
        safe("home") { dpm.clearPackagePersistentPreferredActivities(a, ctx.packageName) }
        safe("lockTaskPackages") { dpm.setLockTaskPackages(a, arrayOf(ctx.packageName)) }
    }

    fun releaseLock(ctx: Context) {
        if (!isOwner(ctx)) return
        val dpm = dpm(ctx); val a = admin(ctx)
        unsuspendAll(ctx)
        LOCK_ONLY.forEach { r -> safe(r) { dpm.clearUserRestriction(a, r) } }
        safe("statusBar") { dpm.setStatusBarDisabled(a, false) }
        safe("home") { dpm.clearPackagePersistentPreferredActivities(a, ctx.packageName) }
        safe("lockTaskPackages") { dpm.setLockTaskPackages(a, arrayOf(ctx.packageName)) }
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
