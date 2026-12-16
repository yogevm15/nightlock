package com.yogev.nightlock

import android.app.Application
import android.app.admin.DevicePolicyManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaximumBlockModeTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun blockMode_suspendsDuringLock_andUnsuspendsAfter() {
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        shadowOf(dpm).setDeviceOwner(Policy.admin(app))
        val ai = android.content.pm.ApplicationInfo().apply { packageName = "com.example.game" }
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = "com.example.game"; applicationInfo = ai
        })
        val st = Store(app)
        st.settings = Settings(places = listOf(Place("Home", 1.0, 1.0)), blockMode = true, blockedApps = setOf("com.example.game"))
        st.configured = true

        st.lockedUntil = System.currentTimeMillis() + 3_600_000
        Enforcer.tick(app)
        assertTrue(dpm.isPackageSuspended(Policy.admin(app), "com.example.game"))
        assertEquals(setOf("com.example.game"), st.suspended)
        assertFalse("block mode must not pin the lock screen", shadowOf(app).nextStartedActivity?.component?.className == LockActivity::class.java.name)

        st.lockedUntil = 1 // lock over
        Enforcer.tick(app)
        assertFalse(dpm.isPackageSuspended(Policy.admin(app), "com.example.game"))
        assertEquals(emptySet<String>(), st.suspended)
    }
}
