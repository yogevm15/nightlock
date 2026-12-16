package com.yogev.nightlock

import android.Manifest
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.location.LocationManager
import android.provider.Settings as AndroidSettings
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StandardModeTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var guard: GuardService

    @Before fun setUp() {
        // Standard mode fully set up: background location, accessibility on, device admin on.
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        AndroidSettings.Secure.putString(app.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ComponentName(app, GuardService::class.java).flattenToString())
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setActiveAdmin(Policy.admin(app))
        val st = Store(app)
        st.settings = Settings(places = listOf(Place("Home", 32.0, 34.0)), allowedApps = setOf("com.example.music"))
        st.configured = true
        guard = Robolectric.setupService(GuardService::class.java)
        while (shadowOf(app).nextStartedActivity != null) { /* drain */ }
    }

    private fun window(pkg: String) {
        guard.onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply { packageName = pkg })
    }

    private fun nextActivity() = shadowOf(app).nextStartedActivity?.component?.className

    @Test fun protectionCountsAsComplete() {
        assertTrue(Protection.standard(app).complete)
        assertTrue(Protection.guarding(app))
    }

    @Test fun duringLock_otherApp_isSentBackToLockScreen() {
        Store(app).lockedUntil = System.currentTimeMillis() + 3_600_000
        window("com.example.game")
        assertEquals(LockActivity::class.java.name, nextActivity())
    }

    @Test fun duringLock_excludedApp_isLeftAlone() {
        Store(app).lockedUntil = System.currentTimeMillis() + 3_600_000
        window("com.example.music")
        assertNull(nextActivity())
    }

    @Test fun blockMode_duringLock_onlyBlockedAppsAreSentAway() {
        Store(app).settings = Store(app).settings.copy(blockMode = true, blockedApps = setOf("com.example.game"))
        Store(app).lockedUntil = System.currentTimeMillis() + 3_600_000
        window("com.example.browser")
        assertNull("non-blocked apps keep working", nextActivity())
        window("com.example.game")
        assertEquals(LockActivity::class.java.name, nextActivity())
    }

    @Test fun blockMode_lockStart_doesNotYankYouFromAnAllowedApp() {
        Store(app).settings = Store(app).settings.copy(blockMode = true, blockedApps = setOf("com.example.game"))
        window("com.example.browser")
        Store(app).lockedUntil = System.currentTimeMillis() + 3_600_000
        GuardService.instance = guard
        Enforcer.tick(app)
        assertNull(nextActivity())
    }

    @Test fun notLocked_appsAreLeftAlone() {
        window("com.example.game")
        assertNull(nextActivity())
    }

    @Test fun autoTimeOff_blocksOtherApps_butNotSettings() {
        AndroidSettings.Global.putInt(app.contentResolver, AndroidSettings.Global.AUTO_TIME, 0)
        window("com.example.game")
        assertEquals(MainActivity::class.java.name, nextActivity())
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500)) // kick debounce
        window("com.android.settings")
        assertNull(nextActivity())
    }

    @Test fun locationOff_duringWindow_locks() {
        shadowOf(app.getSystemService(LocationManager::class.java)).setLocationEnabled(false)
        val now = Schedule.minuteOfDay(System.currentTimeMillis())
        Store(app).settings = Store(app).settings.copy(startMin = (now + 1440 - 30) % 1440, endMin = (now + 30) % 1440)
        Enforcer.tick(app)
        assertTrue("location off at night must count as home", Enforcer.isLocked(app))
    }

    @Test fun notConfigured_nothingIsGuarded() {
        Store(app).configured = false
        assertEquals(false, Protection.guarding(app))
    }
}
