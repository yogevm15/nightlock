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

    /** Wall clock; tests replace it. */
    internal var clock: () -> Long = { System.currentTimeMillis() }

    fun isLocked(ctx: Context, now: Long = clock()) = Store(ctx).lockedUntil > now

    /** Distance (m) from the last fix to each place's center. */
    fun distances(store: Store, s: Settings): List<Pair<Place, Float>> = s.places.map { p ->
        val d = FloatArray(1)
        Location.distanceBetween(store.lastFixLat, store.lastFixLon, p.lat, p.lon, d)
        p to d[0]
    }

    /** The place you're in, else the nearest one, with its distance. Null without a fix or places. */
    fun nearest(store: Store, s: Settings): Pair<Place, Float>? =
        if (store.lastFixTime == 0L) null
        else distances(store, s).let { ds -> ds.firstOrNull { (p, d) -> d <= p.radiusM } ?: ds.minByOrNull { it.second } }

    /** Inside any place, by a fix that's recent enough to trust. */
    fun atHome(store: Store, s: Settings, now: Long): Boolean {
        if (!s.hasHome) return false
        if (now - store.lastFixTime > FIX_MAX_AGE_MS) return false
        return distances(store, s).any { (p, d) -> d <= p.radiusM }
    }

    /**
     * Clearly away from every place: a fresh fix that is outside each radius by more than its
     * own error margin (min 50 m), so GPS drift indoors doesn't end the lock by accident.
     */
    fun clearlyAway(store: Store, s: Settings, now: Long): Boolean {
        if (!s.hasHome) return false
        if (now - store.lastFixTime > 2 * 60 * 1000L) return false
        val margin = maxOf(store.lastFixAccuracy, 50f)
        return distances(store, s).all { (p, d) -> d > p.radiusM + margin }
    }

    fun onLocation(ctx: Context, loc: Location) {
        val mock = if (android.os.Build.VERSION.SDK_INT >= 31) loc.isMock else @Suppress("DEPRECATION") loc.isFromMockProvider
        if (mock) { Log.w(TAG, "ignoring mock location"); return }
        // Ignore very imprecise fixes (e.g. 2 km cell-tower guesses).
        if (loc.hasAccuracy() && loc.accuracy > 500) return
        val st = Store(ctx)
        // When the fix was taken, not when we heard about it (a cached last-known fix can be minutes old).
        val now = clock()
        val ageMs = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000
        val fixTime = if (loc.elapsedRealtimeNanos > 0 && ageMs >= 0) now - ageMs else now
        // GPS, network and fused all report; never let an older fix replace a newer one.
        if (fixTime < st.lastFixTime && st.lastFixTime <= now) return
        st.lastFixLat = loc.latitude; st.lastFixLon = loc.longitude; st.lastFixAccuracy = if (loc.hasAccuracy()) loc.accuracy else 0f
        st.lastFixTime = fixTime
        tick(ctx)
    }

    fun tick(ctx: Context) {
        val now = clock()
        val st = Store(ctx)
        Policy.applyBaseline(ctx)

        // Apply settings whose cool-down has passed (never mid-lock).
        val p = st.pending
        if (p != null && now >= st.pendingApplyAt && st.lockedUntil <= now) {
            st.settings = p; st.pending = null; st.pendingApplyAt = 0
        }

        val s = st.settings
        // A lock never lasts past the next wake-up time (guards against a bad value or a time-zone change while
        // travelling). Not while the time zone is set by hand (Standard mode): picking a zone where it's already
        // morning must not end the lock.
        if (st.lockedUntil > now && st.lockedUntil > Schedule.nextAt(now, s.endMin) &&
            (Policy.isOwner(ctx) || !Protection.autoTimeOff(ctx))) {
            Log.w(TAG, "lock end ${st.lockedUntil} is past the next wake-up; clamping")
            st.lockedUntil = Schedule.nextAt(now, s.endMin)
        }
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
                // Blocked apps can also be visible without being in front (picture-in-picture, split screen).
                guard?.requestSweep()
                // And their notifications, if NightLock may manage them (optional).
                NotificationGuard.instance?.syncHeld()
                NotificationGuard.instance?.sweep()
            }
        } else {
            if (st.lockedUntil != 0L) { st.lockedUntil = 0; Log.i(TAG, "lock over") }
            // Every time, not just once: finishes a release that was interrupted, so the phone can never
            // stay pinned, suspended or with NightLock as its home app outside a lock.
            Policy.releaseLock(ctx)
            Policy.restoreLauncher(ctx)
            NotificationGuard.instance?.syncHeld()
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
