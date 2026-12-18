package com.yogev.nightlock

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.provider.AlarmClock
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Calls and alarms always work; what NightLock hides (notifications) and blocks follows the same rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlwaysAllowedTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val clock = "com.example.clock"
    private val chat = "com.example.chat"
    private val game = "com.example.game"
    private val system = "com.example.systemthing" // no launcher icon

    private fun install(pkg: String, launcher: Boolean = true, vararg actions: String) {
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg; applicationInfo = ApplicationInfo().apply { packageName = pkg }
        })
        fun ri() = ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = pkg; name = "$pkg.Main" } }
        if (launcher) {
            shadowOf(app.packageManager).addResolveInfoForIntent(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), ri())
            shadowOf(app.packageManager).addResolveInfoForIntent(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_INFO).setPackage(pkg), ri())
        }
        for (a in actions) shadowOf(app.packageManager).addResolveInfoForIntent(Intent(a), ri())
    }

    @Before fun apps() {
        install(clock, true, AlarmClock.ACTION_SHOW_ALARMS, AlarmClock.ACTION_SET_ALARM)
        install(chat); install(game); install(system, launcher = false)
    }

    @Test fun alarmAppsAreFound() {
        assertTrue(clock in Policy.alarmPackages(app))
        assertFalse(chat in Policy.alarmPackages(app))
    }

    @Test fun alarmApp_cantBeBlocked() {
        val s = Settings(blockMode = true, blockedApps = setOf(clock, chat))
        assertEquals(listOf(chat), Policy.blockedPackages(app, s))
    }

    @Test fun blockList_hidesOnlyBlockedApps() {
        val s = Settings(blockMode = true, blockedApps = setOf(clock, chat))
        assertTrue(NotificationGuard.shouldHide(app, chat, s))
        assertFalse("not blocked", NotificationGuard.shouldHide(app, game, s))
        assertFalse("alarms always work", NotificationGuard.shouldHide(app, clock, s))
        assertFalse("NightLock itself", NotificationGuard.shouldHide(app, app.packageName, s))
        assertFalse("system notifications", NotificationGuard.shouldHide(app, system, s))
    }

    @Test fun allowList_hidesEverythingNotAllowed() {
        val s = Settings(blockMode = false, allowedApps = setOf(game))
        assertTrue(NotificationGuard.shouldHide(app, chat, s))
        assertFalse("allowed", NotificationGuard.shouldHide(app, game, s))
        assertFalse("alarms always work", NotificationGuard.shouldHide(app, clock, s))
        assertFalse("system notifications", NotificationGuard.shouldHide(app, system, s))
    }
}
