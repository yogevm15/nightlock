package com.yogev.nightlock

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Calendar

/** A place where the night lock applies (home, a partner's place...). */
data class Place(val name: String, val lat: Double, val lon: Double, val radiusM: Int = 150) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("lat", lat).put("lon", lon).put("radiusM", radiusM)

    companion object {
        fun fromJson(o: JSONObject) =
            Place(o.optString("name", "Home"), o.getDouble("lat"), o.getDouble("lon"), o.optInt("radiusM", 150))
    }
}

/** User-editable settings. Times are minutes after midnight (local time). */
data class Settings(
    val startMin: Int = 23 * 60,
    val endMin: Int = 6 * 60 + 30,
    /** The phone locks at night while it's inside any of these. */
    val places: List<Place> = emptyList(),
    val cooldownHours: Int = 24,
    /** End the lock early as soon as GPS shows you've left home. */
    val unlockOnLeave: Boolean = true,
    /** Apps usable during a lock. [DIALER] = whatever the phone's default phone app is. */
    val allowedApps: Set<String> = setOf(DIALER),
    /** false = "allow only [allowedApps]"; true = "block only [blockedApps]". */
    val blockMode: Boolean = false,
    /** Apps blocked during a lock in block mode. */
    val blockedApps: Set<String> = emptySet(),
) {
    val hasHome get() = places.isNotEmpty()

    fun toJson(): String = JSONObject()
        .put("startMin", startMin).put("endMin", endMin)
        .put("places", org.json.JSONArray(places.map { it.toJson() }))
        .put("cooldownHours", cooldownHours)
        .put("unlockOnLeave", unlockOnLeave)
        .put("allowedApps", org.json.JSONArray(allowedApps.sorted()))
        .put("blockMode", blockMode)
        .put("blockedApps", org.json.JSONArray(blockedApps.sorted()))
        .toString()

    companion object {
        const val DIALER = "@dialer"

        private fun strings(a: org.json.JSONArray) = (0 until a.length()).map { a.getString(it) }.toSet()

        fun fromJson(s: String): Settings {
            val o = JSONObject(s)
            val places = o.optJSONArray("places")?.let { a -> (0 until a.length()).map { Place.fromJson(a.getJSONObject(it)) } }
                // Saved before multiple places existed: a single home.
                ?: if (o.has("homeLat") && o.has("homeLon"))
                    listOf(Place("Home", o.getDouble("homeLat"), o.getDouble("homeLon"), o.optInt("radiusM", 150)))
                else emptyList()
            return Settings(
                o.getInt("startMin"), o.getInt("endMin"),
                places, o.getInt("cooldownHours"),
                o.optBoolean("unlockOnLeave", true),
                o.optJSONArray("allowedApps")?.let(::strings) ?: setOf(DIALER),
                o.optBoolean("blockMode", false),
                o.optJSONArray("blockedApps")?.let(::strings) ?: emptySet(),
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
        get() = prefs.getString("settings", null)?.let { runCatching { Settings.fromJson(it) }.getOrNull() } ?: Settings()
        set(v) = prefs.edit().putString("settings", v.toJson()).apply()

    /** Settings waiting for the cool-down to pass before they take effect. */
    var pending: Settings?
        get() = prefs.getString("pending", null)?.let { runCatching { Settings.fromJson(it) }.getOrNull() }
        set(v) = prefs.edit().putString("pending", v?.toJson()).apply()

    var pendingApplyAt: Long
        get() = prefs.getLong("pendingApplyAt", 0)
        set(v) = prefs.edit().putLong("pendingApplyAt", v).apply()

    /** Epoch ms until which the phone stays locked (0 = not locked). */
    var lockedUntil: Long
        get() = prefs.getLong("lockedUntil", 0)
        set(v) = prefs.edit().putLong("lockedUntil", v).commit().let { }

    /** Notifications NightLock snoozed (Standard mode), and the time they were snoozed until. */
    var heldNotifs: Set<String>
        get() = prefs.getStringSet("heldNotifs", emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet("heldNotifs", v).commit().let { }

    var heldUntil: Long
        get() = prefs.getLong("heldUntil", 0)
        set(v) = prefs.edit().putLong("heldUntil", v).commit().let { }

    /** Epoch ms when a requested deactivation becomes allowed (0 = not requested). */
    /** Packages NightLock suspended (Maximum + block mode), so it can always un-suspend exactly those. */
    var suspended: Set<String>
        get() = prefs.getStringSet("suspended", emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet("suspended", v).commit().let { }

    /** Packages Android refused to suspend (e.g. the default launcher). */
    var unsuspendable: Set<String>
        get() = prefs.getStringSet("unsuspendable", emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet("unsuspendable", v).apply()

    /** Standard mode: the user said "Not now" to hiding locked apps' notifications. */
    var notifAccessDismissed: Boolean
        get() = prefs.getBoolean("notifAccessDismissed", false)
        set(v) = prefs.edit().putBoolean("notifAccessDismissed", v).apply()

    /** "userId:package" of apps removed during setup to clear hidden accounts; restored afterwards. */
    var tempRemoved: Set<String>
        get() = prefs.getStringSet("tempRemoved", emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet("tempRemoved", v).commit().let { }

    /** "userId:package" turned off only for the seconds activation takes; turned back on ASAP. */
    var paused: Set<String>
        get() = prefs.getStringSet("paused", emptySet())!!.toSet()
        set(v) = prefs.edit().putStringSet("paused", v).commit().let { }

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
    fun immediatePart(active: Settings, draft: Settings): Settings = active.copy(
        // Allow list: removing an app is stricter.
        allowedApps = active.allowedApps intersect draft.allowedApps,
        // Block list: adding an app is stricter.
        blockedApps = active.blockedApps union draft.blockedApps,
        // Adding a place is stricter (locks in more places); removing or changing one waits.
        places = active.places + draft.places.filter { it !in active.places },
    )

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

    /**
     * Next epoch ms (strictly after [now]) at which the clock reads [minute]. If that time is skipped by a
     * daylight-saving jump, it's the moment of the jump (the first instant the clock is past [minute]).
     */
    fun nextAt(now: Long, minute: Int): Long {
        val zone = java.time.ZoneId.systemDefault()
        val time = java.time.LocalTime.of(minute / 60, minute % 60)
        var date = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        while (true) {
            val wall = java.time.LocalDateTime.of(date, time)
            val tr = zone.rules.getTransition(wall)
            val at = if (tr != null && tr.isGap) tr.instant.toEpochMilli()
                     else wall.atZone(zone).toInstant().toEpochMilli()
            if (at > now) return at
            date = date.plusDays(1)
        }
    }

    fun fmt(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)
}
