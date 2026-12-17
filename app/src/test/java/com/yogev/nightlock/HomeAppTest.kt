package com.yogev.nightlock

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** NightLock may be the home app only during a lock; afterwards the real launcher must come back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeAppTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun homeState() = app.packageManager.getComponentEnabledSetting(Policy.lockHome(app))

    private fun maximumAllowMode(): Store {
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        shadowOf(dpm).setDeviceOwner(Policy.admin(app))
        return Store(app).apply {
            settings = Settings(places = listOf(Place("Home", 1.0, 1.0)))
            configured = true
        }
    }

    @Test fun lockScreenIsHomeOnlyDuringTheLock() {
        val st = maximumAllowMode()
        st.lockedUntil = System.currentTimeMillis() + 3_600_000
        Enforcer.tick(app)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, homeState())

        st.lockedUntil = 1 // night over
        Enforcer.tick(app)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, homeState())
    }

    @Test fun tickHealsALeftoverHomeSetting() {
        maximumAllowMode()
        app.packageManager.setComponentEnabledSetting(Policy.lockHome(app),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        Enforcer.tick(app) // not locked
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, homeState())
    }

    @Test fun openedAsHomeWithoutALock_opensTheRealLauncher() {
        maximumAllowMode()
        val launcher = android.content.ComponentName("com.google.android.apps.nexuslauncher", "com.android.launcher3.Launcher")
        shadowOf(app.packageManager).addActivityIfNotPresent(launcher)
        shadowOf(app.packageManager).addIntentFilterForActivity(launcher,
            android.content.IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT) })
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setClass(app, LockActivity::class.java)
        val activity = Robolectric.buildActivity(LockActivity::class.java, home).create().get()
        assertEquals(launcher, shadowOf(activity).nextStartedActivity?.component)
    }
}
