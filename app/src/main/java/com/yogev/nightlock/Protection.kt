package com.yogev.nightlock

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.PowerManager
import android.provider.Settings as AndroidSettings

/**
 * Two ways to protect the phone:
 *  - MAXIMUM: NightLock is device owner (lock-task mode, Android blocks every escape). No work profile possible.
 *  - STANDARD: device admin + accessibility service. Works with a work profile; can be bypassed via safe mode.
 */
object Protection {
    enum class Mode { MAXIMUM, STANDARD }

    data class Standard(
        val backgroundLocation: Boolean,
        val accessibility: Boolean,
        val admin: Boolean,
        val battery: Boolean,
    ) {
        /** Battery is recommended, not required. */
        val complete get() = backgroundLocation && accessibility && admin
    }

    fun standard(ctx: Context) = Standard(
        backgroundLocation = ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED,
        accessibility = accessibilityEnabled(ctx),
        admin = Policy.dpm(ctx).isAdminActive(Policy.admin(ctx)),
        battery = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
    )

    fun accessibilityEnabled(ctx: Context): Boolean {
        val me = ComponentName(ctx, GuardService::class.java)
        val list = AndroidSettings.Secure.getString(ctx.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return list.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    /** Is the phone actually protected right now (either mode)? */
    fun active(ctx: Context) = Policy.isOwner(ctx) || standard(ctx).complete

    fun mode(ctx: Context) = if (Policy.isOwner(ctx)) Mode.MAXIMUM else Mode.STANDARD

    /** Standard mode can't force automatic time, so turning it off counts as tampering. */
    fun autoTimeOff(ctx: Context): Boolean {
        val r = ctx.contentResolver
        return AndroidSettings.Global.getInt(r, AndroidSettings.Global.AUTO_TIME, 1) == 0 ||
            AndroidSettings.Global.getInt(r, AndroidSettings.Global.AUTO_TIME_ZONE, 1) == 0
    }

    fun locationOff(ctx: Context) = !ctx.getSystemService(LocationManager::class.java).isLocationEnabled

    /**
     * Standard mode is protected and configured, and removal hasn't been unlocked yet:
     * the guard should block the Settings pages that could turn NightLock off.
     */
    fun guarding(ctx: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (Policy.isOwner(ctx)) return false
        val st = Store(ctx)
        if (!st.configured) return false
        if (st.deactivateAt in 1..now) return false
        return standard(ctx).complete
    }
}
