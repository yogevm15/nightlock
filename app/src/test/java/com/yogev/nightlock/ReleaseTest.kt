package com.yogev.nightlock

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Outside a lock the phone must always end up fully normal, even if an earlier release was cut short.
 * (The full-device version of these checks is e2e/run.sh on an emulator.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReleaseTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val dpm get() = app.getSystemService(DevicePolicyManager::class.java)
    private val a get() = Policy.admin(app)

    private fun owner(block: Boolean = false): Store {
        shadowOf(dpm).setDeviceOwner(a)
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = "com.example.game"
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "com.example.game" }
        })
        return Store(app).apply {
            settings = Settings(places = listOf(Place("Home", 1.0, 1.0)), blockMode = block, blockedApps = setOf("com.example.game"))
            configured = true
        }
    }

    @Test fun interruptedRelease_isFinishedByTheNextTick() {
        owner()
        // A lock that was engaged and then the app died right after clearing the lock flag.
        Store(app).lockedUntil = System.currentTimeMillis() + 3_600_000
        Enforcer.tick(app)
        assertTrue(dpm.getLockTaskPackages(a).isNotEmpty())
        Store(app).lockedUntil = 0 // flag cleared, releaseLock never ran

        Enforcer.tick(app)
        assertArrayEquals("nothing may stay pinned", arrayOf<String>(), dpm.getLockTaskPackages(a))
        val um = app.getSystemService(UserManager::class.java)
        assertFalse(um.hasUserRestriction(UserManager.DISALLOW_USB_FILE_TRANSFER))
    }

    @Test fun suspendedApps_areUnsuspendedEvenIfTheRecordWasLost() {
        val st = owner(block = true)
        st.lockedUntil = System.currentTimeMillis() + 3_600_000
        Enforcer.tick(app)
        assertTrue(dpm.isPackageSuspended(a, "com.example.game"))
        st.suspended = emptySet() // record lost
        st.lockedUntil = 1

        Enforcer.tick(app)
        assertFalse(dpm.isPackageSuspended(a, "com.example.game"))
    }

    @Test fun lockNeverOutlastsTheNextWakeUp() {
        val st = owner()
        val now = System.currentTimeMillis()
        st.lockedUntil = now + 5 * 24 * 3_600_000L // bogus: 5 days
        Enforcer.tick(app)
        assertEquals(Schedule.nextAt(System.currentTimeMillis(), st.settings.endMin), st.lockedUntil)
        assertTrue(st.lockedUntil - now <= 24 * 3_600_000L)
    }

    @Test fun corruptSettings_doNotCrash() {
        app.createDeviceProtectedStorageContext().getSharedPreferences("nightlock", 0).edit()
            .putString("settings", "{not json").putString("pending", "[]").commit()
        assertEquals(Settings(), Store(app).settings)
        assertEquals(null, Store(app).pending)
        Enforcer.tick(app)
    }
}
