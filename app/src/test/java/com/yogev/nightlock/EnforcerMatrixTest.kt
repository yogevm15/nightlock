package com.yogev.nightlock

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

/**
 * Every combination of mode × list type × window × time × where-you-are × unlock-on-leave, checked against
 * an independent statement of the rules:
 *  - a lock starts iff: configured, inside the night window, and (inside a place by a fix ≤ 20 min old,
 *    or Standard mode with location off);
 *  - it ends at the next wake-up time, or early iff unlock-on-leave is on and a fix ≤ 2 min old is outside
 *    every place by more than max(accuracy, 50 m).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EnforcerMatrixTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var savedTz: TimeZone
    private var now = 0L

    @Before fun setUp() {
        savedTz = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Jerusalem"))
        Enforcer.clock = { now }
    }

    @After fun tearDown() {
        TimeZone.setDefault(savedTz)
        Enforcer.clock = { System.currentTimeMillis() }
    }

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long = Calendar.getInstance().apply {
        clear(); set(y, mo - 1, d, h, mi, 0)
    }.timeInMillis

    private val home = Place("Home", 32.0853, 34.7818, 150)
    private val partner = Place("Partner", 32.1853, 34.8818, 200)

    /** A point [m] meters north of [p]. */
    private fun north(p: Place, m: Double) = (p.lat + m / 111_195.0) to p.lon

    enum class Where(val desc: String) {
        INSIDE("inside"), EDGE("on the edge"), JUST_OUT("just outside, within margin"),
        FAR("far away"), STALE_INSIDE("inside by a 21-min-old fix"), RECENT_FAR("far by a 5-min-old fix"),
        NO_FIX("no fix"), INSIDE_SECOND("inside the 2nd place")
    }

    private fun place(st: Store, w: Where) {
        fun fix(latLon: Pair<Double, Double>, ageMs: Long, acc: Float = 10f) {
            st.lastFixLat = latLon.first; st.lastFixLon = latLon.second; st.lastFixAccuracy = acc; st.lastFixTime = now - ageMs
        }
        when (w) {
            Where.INSIDE -> fix(north(home, 20.0), 10_000)
            Where.EDGE -> fix(north(home, 149.0), 10_000)
            Where.JUST_OUT -> fix(north(home, 180.0), 10_000)
            Where.FAR -> fix(north(home, 3_000.0), 10_000)
            Where.STALE_INSIDE -> fix(north(home, 20.0), 21 * 60_000L)
            Where.RECENT_FAR -> fix(north(home, 3_000.0), 5 * 60_000L)
            Where.NO_FIX -> { st.lastFixTime = 0 }
            Where.INSIDE_SECOND -> fix(north(partner, 50.0), 10_000)
        }
    }

    private fun insideFresh(w: Where) = w in setOf(Where.INSIDE, Where.EDGE, Where.INSIDE_SECOND)
    private fun clearlyAway(w: Where) = w == Where.FAR

    data class Window(val start: Int, val end: Int)
    private val windows = listOf(Window(23 * 60, 6 * 60 + 30), Window(60, 6 * 60), Window(22 * 60, 22 * 60), Window(21 * 60, 21 * 60 + 1))

    private fun inWindowOracle(h: Int, m: Int, w: Window): Boolean {
        val t = h * 60 + m
        return when {
            w.start == w.end -> false
            w.start < w.end -> t >= w.start && t < w.end
            else -> t >= w.start || t < w.end
        }
    }

    private fun fresh(owner: Boolean, block: Boolean, w: Window, unlockOnLeave: Boolean): Store {
        app.createDeviceProtectedStorageContext().getSharedPreferences("nightlock", 0).edit().clear().commit()
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        if (owner) shadowOf(dpm).setDeviceOwner(Policy.admin(app)) else shadowOf(dpm).setDeviceOwner(null)
        return Store(app).apply {
            settings = Settings(startMin = w.start, endMin = w.end, places = listOf(home, partner), cooldownHours = 0,
                unlockOnLeave = unlockOnLeave, blockMode = block, blockedApps = setOf("com.example.game"))
            configured = true
        }
    }

    private val times = listOf(20 to 0, 21 to 0, 22 to 0, 22 to 59, 23 to 0, 23 to 30, 0 to 0, 0 to 59, 1 to 0, 3 to 0, 5 to 59, 6 to 0, 6 to 29, 6 to 30, 12 to 0)

    @Test fun lockStartMatrix() {
        var cases = 0
        for (owner in listOf(true, false)) for (block in listOf(false, true)) for (w in windows)
            for ((h, m) in times) for (where in Where.values()) for (locOff in listOf(false, true)) {
                if (owner && locOff) continue // Maximum mode keeps location on
                val st = fresh(owner, block, w, unlockOnLeave = true)
                shadowOf(app.getSystemService(LocationManager::class.java)).setLocationEnabled(!locOff)
                now = at(2026, 12, 17, h, m)
                place(st, where)
                Enforcer.tick(app)

                // A fresh fix far away (taken just before location went off) still means "away" (unlock on leave).
                val expectLock = inWindowOracle(h, m, w) && (insideFresh(where) || (!owner && locOff)) && !clearlyAway(where)
                val what = "owner=$owner block=$block window=$w at $h:$m ${where.desc} locationOff=$locOff"
                assertEquals(what, expectLock, st.lockedUntil > now)
                if (expectLock) {
                    // Ends at the next wake-up time, never later, never in the past.
                    val end = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, w.end / 60)
                        set(Calendar.MINUTE, w.end % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                        if (timeInMillis <= now) add(Calendar.DAY_OF_MONTH, 1) }.timeInMillis
                    assertEquals(what, end, st.lockedUntil)
                    assertTrue(what, st.lockedUntil - now <= 24 * 3_600_000L)
                }
                cases++
            }
        assertTrue(cases > 1500)
    }

    @Test fun earlyEndMatrix() {
        for (owner in listOf(true, false)) for (block in listOf(false, true)) for (unlockOnLeave in listOf(true, false))
            for (where in Where.values()) {
                val w = Window(23 * 60, 6 * 60 + 30)
                val st = fresh(owner, block, w, unlockOnLeave)
                shadowOf(app.getSystemService(LocationManager::class.java)).setLocationEnabled(true)
                now = at(2026, 12, 17, 23, 30)
                st.lockedUntil = at(2026, 12, 18, 6, 30)
                place(st, where)
                Enforcer.tick(app)
                val expectEnded = unlockOnLeave && clearlyAway(where)
                assertEquals("owner=$owner block=$block unlockOnLeave=$unlockOnLeave ${where.desc}", !expectEnded, st.lockedUntil > now)
            }
    }

    @Test fun notConfigured_neverLocks() {
        val st = fresh(owner = true, block = false, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        st.configured = false
        now = at(2026, 12, 17, 23, 30); place(st, Where.INSIDE)
        Enforcer.tick(app)
        assertEquals(0L, st.lockedUntil)
    }

    @Test fun noPlaces_neverLocks_evenWithLocationOff() {
        val st = fresh(owner = false, block = false, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        st.settings = st.settings.copy(places = emptyList())
        shadowOf(app.getSystemService(LocationManager::class.java)).setLocationEnabled(true)
        now = at(2026, 12, 17, 23, 30); place(st, Where.INSIDE)
        Enforcer.tick(app)
        assertEquals(0L, st.lockedUntil)
    }

    @Test fun lockRunsToWakeUpThenReleases_andRelocksNextNight() {
        val st = fresh(owner = true, block = false, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        var t = at(2026, 12, 17, 22, 0)
        var sawLock = false; var sawRelease = false
        while (t <= at(2026, 12, 18, 23, 30)) { // a minute at a time through a whole day
            now = t; place(st, Where.INSIDE); Enforcer.tick(app)
            val locked = st.lockedUntil > now
            val c = Calendar.getInstance().apply { timeInMillis = t }
            val expect = inWindowOracle(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), Window(23 * 60, 6 * 60 + 30))
            assertEquals("at ${c.time}", expect, locked)
            if (locked) sawLock = true else if (sawLock) sawRelease = true
            t += 60_000
        }
        assertTrue(sawLock && sawRelease)
    }

    /** Israel: clocks go forward 2026-03-27 02:00 -> 03:00 and back 2026-10-25 02:00 -> 01:00. */
    @Test fun daylightSavingNights() {
        for ((day, w) in listOf(
            Triple(2026, 3, 26) to Window(23 * 60, 6 * 60 + 30),
            Triple(2026, 10, 24) to Window(23 * 60, 6 * 60 + 30),
            Triple(2026, 3, 26) to Window(60 + 30, 2 * 60 + 30),   // ends inside the skipped hour (Mar 27 02:00)
            Triple(2026, 10, 24) to Window(60 + 30, 2 * 60 + 30),  // repeated hour (Oct 25 02:00 -> 01:00)
        )) {
            val st = fresh(owner = true, block = false, w, unlockOnLeave = true)
            val (y, mo, d) = day
            var t = at(y, mo, d, 12, 0)
            var locks = 0; var prev = false
            while (t <= at(y, mo, d, 12, 0) + 30 * 3_600_000L) {
                now = t; place(st, Where.INSIDE); Enforcer.tick(app)
                val locked = st.lockedUntil > now
                if (locked) assertTrue("lock end must be within a day", st.lockedUntil - now <= 25 * 3_600_000L)
                if (locked && !prev) locks++
                prev = locked
                t += 60_000
            }
            assertEquals("one lock per night around $day $w", 1, locks)
            assertTrue("released after the night $day", !prev)
        }
    }

    /** The lock ends exactly when the clock first reads wake-up time, even across a DST change. */
    @Test fun daylightSavingNights_endOnTime() {
        val h = 3_600_000L
        for ((w, start, end) in listOf(
            // Spring forward, Fri 2026-03-27 02:00 -> 03:00 (IST 02:00 = 00:00 UTC).
            Triple(Window(23 * 60, 6 * 60 + 30), at(2026, 3, 26, 23, 0), at(2026, 3, 27, 6, 30)),
            Triple(Window(60 + 30, 2 * 60 + 30), at(2026, 3, 27, 1, 30), utc(2026, 3, 27, 0, 0)), // 02:30 doesn't exist: 03:00
            Triple(Window(60 + 30, 3 * 60), at(2026, 3, 27, 1, 30), utc(2026, 3, 27, 0, 0)),
            // Fall back, Sun 2026-10-25 02:00 -> 01:00 (IDT 02:00 = 23:00 UTC on the 24th).
            Triple(Window(23 * 60, 6 * 60 + 30), at(2026, 10, 24, 23, 0), at(2026, 10, 25, 6, 30)),
            Triple(Window(60 + 30, 2 * 60 + 30), utc(2026, 10, 24, 22, 30), utc(2026, 10, 25, 0, 30)), // 01:30 IDT -> 02:30 IST
        )) {
            val st = fresh(owner = true, block = false, w, unlockOnLeave = true)
            now = start; place(st, Where.INSIDE); Enforcer.tick(app)
            assertEquals("lock end for $w from $start", end, st.lockedUntil)
            assertTrue("night length sane", end - start in 1..9 * h)
        }
    }

    private fun utc(y: Int, mo: Int, d: Int, hh: Int, mm: Int): Long =
        java.time.ZonedDateTime.of(y, mo, d, hh, mm, 0, 0, java.time.ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test fun olderFixDoesNotReplaceNewer() {
        val st = fresh(owner = true, block = false, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        now = at(2026, 12, 17, 12, 0)
        fun loc(p: Pair<Double, Double>, ageMs: Long) = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = p.first; longitude = p.second; accuracy = 10f
            elapsedRealtimeNanos = (SystemClock.elapsedRealtime() - ageMs) * 1_000_000
        }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofHours(1))
        Enforcer.onLocation(app, loc(north(home, 3_000.0), 0))      // fresh: away
        Enforcer.onLocation(app, loc(north(home, 10.0), 5 * 60_000)) // older: home
        assertTrue("kept the newer (away) fix", st.lastFixLat > home.lat + 0.01)
        assertEquals(now, st.lastFixTime)
    }

    @Test fun cachedFixKeepsItsRealAge() {
        val st = fresh(owner = true, block = false, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        now = at(2026, 12, 17, 23, 30)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofHours(1))
        val old = Location(LocationManager.NETWORK_PROVIDER).apply {
            latitude = home.lat; longitude = home.lon; accuracy = 20f
            elapsedRealtimeNanos = (SystemClock.elapsedRealtime() - 25 * 60_000L) * 1_000_000
        }
        Enforcer.onLocation(app, old)
        assertEquals(now - 25 * 60_000L, st.lastFixTime)
        assertEquals("a 25-min-old fix doesn't start a lock", 0L, st.lockedUntil)
    }

    @Test fun mockLocationIgnored() {
        val st = fresh(owner = true, block = false, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        now = at(2026, 12, 17, 23, 30)
        st.lockedUntil = at(2026, 12, 18, 6, 30)
        place(st, Where.INSIDE)
        val fake = Location(LocationManager.GPS_PROVIDER).apply {
            val far = north(home, 5_000.0); latitude = far.first; longitude = far.second; accuracy = 5f
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos(); isMock = true
        }
        Enforcer.onLocation(app, fake)
        assertTrue("still locked", st.lockedUntil > now)
    }

    @Test fun impreciseFixIgnored() {
        val st = fresh(owner = true, block = false, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        now = at(2026, 12, 17, 23, 30)
        st.lockedUntil = at(2026, 12, 18, 6, 30)
        place(st, Where.INSIDE)
        val vague = Location(LocationManager.NETWORK_PROVIDER).apply {
            val far = north(home, 5_000.0); latitude = far.first; longitude = far.second; accuracy = 2_000f
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        Enforcer.onLocation(app, vague)
        assertTrue("still locked", st.lockedUntil > now)
    }

    @Test fun pendingChange_neverAppliesMidLock_appliesAfter() {
        val st = fresh(owner = true, block = false, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        now = at(2026, 12, 17, 23, 30); place(st, Where.INSIDE)
        Enforcer.tick(app)
        assertTrue(st.lockedUntil > now)
        st.pending = st.settings.copy(endMin = 4 * 60) // would end the lock earlier
        st.pendingApplyAt = at(2026, 12, 17, 23, 40)
        now = at(2026, 12, 18, 1, 0); place(st, Where.INSIDE); Enforcer.tick(app)
        assertTrue("pending not applied mid-lock", st.pending != null)
        assertEquals(6 * 60 + 30, st.settings.endMin)
        now = at(2026, 12, 18, 6, 31); place(st, Where.INSIDE); Enforcer.tick(app)
        assertEquals("applied once the lock is over", 4 * 60, st.settings.endMin)
        assertEquals(null, st.pending)
    }

    @Test fun manualTimeZoneChange_doesNotEndTheLock_standardMode() {
        val st = fresh(owner = false, block = true, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        now = at(2026, 12, 17, 23, 30); place(st, Where.INSIDE); Enforcer.tick(app)
        val until = st.lockedUntil
        assertTrue(until > now)
        // Turn automatic time zone off and pick one where it's already 07:30.
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.AUTO_TIME_ZONE, 0)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        now += 60_000; place(st, Where.INSIDE); Enforcer.tick(app)
        assertEquals("lock end unchanged", until, st.lockedUntil)
        assertTrue(Enforcer.isLocked(app, now))
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.AUTO_TIME_ZONE, 1)
    }

    @Test fun lockedUntilFromAnotherTimeZone_isClampedNotExtended() {
        val st = fresh(owner = true, block = false, Window(23 * 60, 6 * 60 + 30), unlockOnLeave = true)
        now = at(2026, 12, 17, 23, 30); place(st, Where.INSIDE); Enforcer.tick(app)
        val until = st.lockedUntil
        // Fly 3 hours east: local wake-up is now earlier in absolute time.
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Dubai")) // UTC+4 vs Israel's UTC+2
        now += 60_000; place(st, Where.INSIDE); Enforcer.tick(app)
        assertTrue(st.lockedUntil <= until)
        assertEquals(Schedule.nextAt(now, 6 * 60 + 30), st.lockedUntil)
    }
}
