package com.yogev.nightlock

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.SystemClock
import android.util.Log

/** The decision logic. Safe to call as often as you like. */
object Enforcer {
    private const val TAG = "NightLock"
    /** A location fix older than this is not trusted to say "you're home". */
    const val FIX_MAX_AGE_MS = 20 * 60 * 1000L

    fun isLocked(ctx: Context, now: Long = System.currentTimeMillis()) = Store(ctx).lockedUntil > now

    fun atHome(store: Store, s: Settings, now: Long): Boolean {
        if (!s.hasHome) return false
        if (now - store.lastFixTime > FIX_MAX_AGE_MS) return false
        val d = FloatArray(1)
        Location.distanceBetween(store.lastFixLat, store.lastFixLon, s.homeLat, s.homeLon, d)
        return d[0] <= s.radiusM
    }

    /**
     * Clearly away from home: a fresh fix that is outside the radius by more than its
     * own error margin (min 50 m), so GPS drift indoors doesn't end the lock by accident.
     */
    fun clearlyAway(store: Store, s: Settings, now: Long): Boolean {
        if (!s.hasHome) return false
        if (now - store.lastFixTime > 2 * 60 * 1000L) return false
        val d = FloatArray(1)
        Location.distanceBetween(store.lastFixLat, store.lastFixLon, s.homeLat, s.homeLon, d)
        return d[0] > s.radiusM + maxOf(store.lastFixAccuracy, 50f)
    }

    fun onLocation(ctx: Context, loc: Location) {
        val mock = if (android.os.Build.VERSION.SDK_INT >= 31) loc.isMock else @Suppress("DEPRECATION") loc.isFromMockProvider
        if (mock) { Log.w(TAG, "ignoring mock location"); return }
        // Ignore very imprecise fixes (e.g. 2 km cell-tower guesses).
        if (loc.hasAccuracy() && loc.accuracy > 500) return
        val st = Store(ctx)
        st.lastFixLat = loc.latitude; st.lastFixLon = loc.longitude; st.lastFixAccuracy = if (loc.hasAccuracy()) loc.accuracy else 0f
        st.lastFixTime = System.currentTimeMillis()
        tick(ctx)
    }

    fun tick(ctx: Context) {
        val now = System.currentTimeMillis()
        val st = Store(ctx)
        Policy.applyBaseline(ctx)

        // Apply settings whose cool-down has passed (never mid-lock).
        val p = st.pending
        if (p != null && now >= st.pendingApplyAt && st.lockedUntil <= now) {
            st.settings = p; st.pending = null; st.pendingApplyAt = 0
        }

        val s = st.settings
        // Standard mode can't stop you switching location off, so "location off" counts as home (fail closed).
        val home = atHome(st, s, now) || (!Policy.isOwner(ctx) && Protection.locationOff(ctx))
        if (st.configured && st.lockedUntil <= now && Schedule.inWindow(now, s) && home) {
            st.lockedUntil = Schedule.nextAt(now, s.endMin)
            Log.i(TAG, "LOCKING until ${st.lockedUntil}")
        }

        if (st.lockedUntil > now && s.unlockOnLeave && clearlyAway(st, s, now)) {
            Log.i(TAG, "left home -> ending lock early")
            st.lockedUntil = 1 // non-zero so the release branch below runs
        }

        if (st.lockedUntil > now) {
            if (Policy.isOwner(ctx)) {
                Policy.engageLock(ctx)
                // Block mode: suspended apps do the work; nothing to pin.
                if (s.blockMode) { scheduleNext(ctx, st, now); return }
                // Already pinned (lock screen or an emergency call in the dialer) -> don't yank the user around.
                val am = ctx.getSystemService(ActivityManager::class.java)
                if (am?.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_LOCKED) {
                    ctx.startActivity(Intent(ctx, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } else {
                // Standard mode: the accessibility guard knows what's in front; leave excluded apps alone.
                val guard = GuardService.instance
                val fg = GuardService.foreground
                if (guard == null && s.blockMode) {
                    // Nothing to do until the guard is back; it blocks apps as they open.
                } else if (guard == null) {
                    try { ctx.startActivity(Intent(ctx, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (_: Exception) {}
                } else if (fg == null && !s.blockMode) guard.toLockScreen()
                else if (fg != null && !guard.allowedDuringLock(fg)) guard.toLockScreen()
            }
        } else {
            if (st.lockedUntil != 0L) { st.lockedUntil = 0; Policy.releaseLock(ctx) }
        }
        scheduleNext(ctx, st, now)
    }

    /** Backup wake-ups in case the service gets killed. */
    private fun scheduleNext(ctx: Context, st: Store, now: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val s = st.settings
        val targets = listOfNotNull(
            Schedule.nextAt(now, s.startMin),
            st.lockedUntil.takeIf { it > now },
            st.pendingApplyAt.takeIf { it > now },
            now + 5 * 60_000L,
        )
        val at = targets.min()
        val pi = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, AlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val elapsed = SystemClock.elapsedRealtime() + (at - now).coerceAtLeast(1000)
        try {
            if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, pi)
            else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, pi)
        }
    }
}
