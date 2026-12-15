package com.yogev.nightlock

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Calendar

/** User-editable settings. Times are minutes after midnight (local time). */
data class Settings(
    val startMin: Int = 23 * 60,
    val endMin: Int = 6 * 60 + 30,
    val homeLat: Double = Double.NaN,
    val homeLon: Double = Double.NaN,
    val radiusM: Int = 150,
    val cooldownHours: Int = 24,
    /** End the lock early as soon as GPS shows you've left home. */
    val unlockOnLeave: Boolean = true,
    /** Apps usable during a lock. [DIALER] = whatever the phone's default phone app is. */
    val allowedApps: Set<String> = setOf(DIALER),
) {
    val hasHome get() = !homeLat.isNaN() && !homeLon.isNaN()

    fun toJson(): String = JSONObject()
        .put("startMin", startMin).put("endMin", endMin)
        .apply { if (hasHome) put("homeLat", homeLat).put("homeLon", homeLon) }
        .put("radiusM", radiusM).put("cooldownHours", cooldownHours)
        .put("unlockOnLeave", unlockOnLeave)
        .put("allowedApps", org.json.JSONArray(allowedApps.sorted()))
        .toString()

    companion object {
        const val DIALER = "@dialer"

        fun fromJson(s: String): Settings {
            val o = JSONObject(s)
            return Settings(
                o.getInt("startMin"), o.getInt("endMin"),
                o.optDouble("homeLat", Double.NaN), o.optDouble("homeLon", Double.NaN),
                o.getInt("radiusM"), o.getInt("cooldownHours"),
                o.optBoolean("unlockOnLeave", true),
                o.optJSONArray("allowedApps")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    ?: setOf(DIALER),
            )
        }
    }
}

/**
 * Persistent state. Stored in device-protected storage so it is readable
 * right after a reboot, before the user enters their PIN.
 */
class Store(context: Context) {
    private val prefs: SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences("nightlock", Context.MODE_PRIVATE)

    var configured: Boolean
        get() = prefs.getBoolean("configured", false)
        set(v) = prefs.edit().putBoolean("configured", v).apply()

    var settings: Settings
        get() = prefs.getString("settings", null)?.let(Settings::fromJson) ?: Settings()
        set(v) = prefs.edit().putString("settings", v.toJson()).apply()

    /** Settings waiting for the cool-down to pass before they take effect. */
    var pending: Settings?
        get() = prefs.getString("pending", null)?.let(Settings::fromJson)
        set(v) = prefs.edit().putString("pending", v?.toJson()).apply()

    var pendingApplyAt: Long
        get() = prefs.getLong("pendingApplyAt", 0)
        set(v) = prefs.edit().putLong("pendingApplyAt", v).apply()

    /** Epoch ms until which the phone stays locked (0 = not locked). */
    var lockedUntil: Long
        get() = prefs.getLong("lockedUntil", 0)
        set(v) = prefs.edit().putLong("lockedUntil", v).commit().let { }

    /** Epoch ms when a requested deactivation becomes allowed (0 = not requested). */
    var deactivateAt: Long
        get() = prefs.getLong("deactivateAt", 0)
        set(v) = prefs.edit().putLong("deactivateAt", v).apply()

    var lastFixLat: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong("fixLat", java.lang.Double.doubleToLongBits(Double.NaN)))
        set(v) = prefs.edit().putLong("fixLat", java.lang.Double.doubleToLongBits(v)).apply()
    var lastFixLon: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong("fixLon", java.lang.Double.doubleToLongBits(Double.NaN)))
        set(v) = prefs.edit().putLong("fixLon", java.lang.Double.doubleToLongBits(v)).apply()
    var lastFixAccuracy: Float
        get() = prefs.getFloat("fixAcc", 0f)
        set(v) = prefs.edit().putFloat("fixAcc", v).apply()
    var lastFixTime: Long
        get() = prefs.getLong("fixTime", 0)
        set(v) = prefs.edit().putLong("fixTime", v).apply()
}

/**
 * Splits an edit into what may apply right away and what must wait for the cool-down.
 * Making things stricter (removing an excluded app) is never delayed; everything else is.
 */
object Changes {
    fun immediatePart(active: Settings, draft: Settings): Settings =
        active.copy(allowedApps = active.allowedApps intersect draft.allowedApps)

    fun needsCooldown(active: Settings, draft: Settings) = draft != immediatePart(active, draft)
}

object Schedule {
    fun minuteOfDay(now: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
    }

    fun inWindow(now: Long, s: Settings): Boolean {
        if (s.startMin == s.endMin) return false
        val m = minuteOfDay(now)
        return if (s.startMin < s.endMin) m >= s.startMin && m < s.endMin
        else m >= s.startMin || m < s.endMin
    }

    /** Next epoch ms (strictly after [now]) at which the clock reads [minute]. */
    fun nextAt(now: Long, minute: Int): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, minute / 60)
            set(Calendar.MINUTE, minute % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    fun fmt(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)
}
