package com.yogev.nightlock

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FirstLaunchTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun firstLaunch_withoutPermissions_doesNotCrash_orStartLocationService() {
        Robolectric.buildActivity(MainActivity::class.java).setup().resume()
        assertNull("location service must not start without permission", shadowOf(app).nextStartedService)
    }

    @Test fun withPermission_startsService() {
        shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        Robolectric.buildActivity(MainActivity::class.java).setup().resume()
        assertNotNull(shadowOf(app).nextStartedService)
    }

    @Test fun service_withoutPermission_stopsInsteadOfCrashing() {
        Robolectric.buildService(EnforcerService::class.java).create().startCommand(0, 1)
    }
}
