package com.yogev.nightlock

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.yogev.nightlock.ui.NightLockTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The main screen's safety flows, clicked through like a user would. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h2000dp")
class UiFlowTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val home = Place("Home", 32.0853, 34.7818, 150)

    @Before fun owner() {
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setDeviceOwner(Policy.admin(app))
        shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun nowMinute() = Schedule.minuteOfDay(System.currentTimeMillis())

    /** Store with a night that is on right now (or not), and a fresh fix at home. */
    private fun store(nightNow: Boolean, configured: Boolean): Store = Store(app).apply {
        val m = nowMinute()
        settings = if (nightNow) Settings(startMin = (m + 1439) % 1440, endMin = (m + 60) % 1440, places = listOf(home), cooldownHours = 0)
                   else Settings(startMin = (m + 120) % 1440, endMin = (m + 180) % 1440, places = listOf(home), cooldownHours = 0)
        this.configured = configured
        lastFixLat = home.lat; lastFixLon = home.lon; lastFixAccuracy = 10f; lastFixTime = System.currentTimeMillis()
    }

    private fun show() = rule.setContent { NightLockTheme { MainScreen() } }

    @Test fun activatingAtNightAtHome_warnsFirst_cancelDoesNothing() {
        val st = store(nightNow = true, configured = false)
        show()
        rule.onNodeWithText("Activate").performClick()
        rule.onNodeWithText("This locks your phone now").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertFalse(st.configured)
        assertEquals(0L, st.lockedUntil)
    }

    @Test fun activatingAtNightAtHome_lockNow_locks() {
        val st = store(nightNow = true, configured = false)
        show()
        rule.onNodeWithText("Activate").performClick()
        rule.onNodeWithText("Lock now").performClick()
        rule.waitForIdle()
        assertTrue(st.configured)
        assertTrue("locked after confirming", st.lockedUntil > System.currentTimeMillis())
    }

    @Test fun activatingDuringTheDay_noWarning() {
        val st = store(nightNow = false, configured = false)
        show()
        rule.onNodeWithText("Activate").performClick()
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("This locks your phone now").fetchSemanticsNodes().size)
        assertTrue(st.configured)
        assertEquals(0L, st.lockedUntil)
    }

    @Test fun appsStillTurnedOff_areShown() {
        val pkg = "com.example.chat"
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg; applicationInfo = ApplicationInfo().apply { packageName = pkg }
        })
        app.packageManager.setApplicationEnabledSetting(pkg, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, 0)
        val st = store(nightNow = false, configured = true)
        st.tempRemoved = setOf("0:$pkg")
        show()
        rule.onNodeWithText("Apps still turned off").assertIsDisplayed()
        rule.onNodeWithText(pkg).assertIsDisplayed()
    }

    @Test fun appsStillTurnedOff_disappearOnceReEnabled() {
        val pkg = "com.example.chat"
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg; applicationInfo = ApplicationInfo().apply { packageName = pkg }
        })
        app.packageManager.setApplicationEnabledSetting(pkg, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, 0)
        val st = store(nightNow = false, configured = true)
        st.tempRemoved = setOf("0:$pkg")
        show()
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("Apps still turned off").fetchSemanticsNodes().size)
        assertTrue(st.tempRemoved.isEmpty())
    }

    @Test fun removeNow_isRefusedDuringALock() {
        val st = store(nightNow = true, configured = true)
        st.lockedUntil = System.currentTimeMillis() + 3_600_000
        st.deactivateAt = 1 // cool-down long over
        show()
        rule.onNodeWithText("Remove now").performScrollTo().performClick()
        rule.onNodeWithText("Remove").performClick()
        rule.waitForIdle()
        assertTrue("still device owner", Policy.isOwner(app))
        assertTrue(st.configured)
    }

    @Test fun blockList_phoneAppCantBeBlocked() {
        val st = store(nightNow = false, configured = true)
        st.settings = st.settings.copy(blockMode = true, blockedApps = setOf(Settings.DIALER))
        show()
        rule.onNodeWithText("Not blocked: calls always work").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Calls always work during a lock, whatever you choose here.").assertIsDisplayed()
    }

    @Test fun allowList_withoutPhoneApp_saysCallsStillWork() {
        val st = store(nightNow = false, configured = true)
        st.settings = st.settings.copy(allowedApps = emptySet())
        show()
        rule.onNodeWithText("Calls always work: you can still answer calls and make emergency calls, " +
            "the phone app just isn't on the lock screen.").performScrollTo().assertIsDisplayed()
    }

    @Test fun sameBedtimeAndWakeUp_cantBeSaved() {
        val st = store(nightNow = false, configured = false)
        st.settings = st.settings.copy(endMin = st.settings.startMin)
        show()
        rule.onNodeWithText("Bedtime and wake-up can't be the same time").assertIsDisplayed()
        rule.onNodeWithText("Activate").assertIsNotEnabled()
    }
}
