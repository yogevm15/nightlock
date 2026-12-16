package com.yogev.nightlock

import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class PauseGoogleTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val calls = mutableListOf<String>()
    private val original = ShizukuSetup.runner
    private val originalNudge = ShizukuSetup.nudge

    @After fun restore() { ShizukuSetup.runner = original; ShizukuSetup.nudge = originalNudge }

    private fun fake(dpm: () -> Pair<Int, String>) {
        var googleOn = true
        ShizukuSetup.runner = { cmd ->
            val c = cmd.joinToString(" "); calls += c
            when {
                c.startsWith("pm disable-user") -> { googleOn = false; 0 to "disabled" }
                c.startsWith("pm enable") -> { googleOn = true; 0 to "enabled" }
                c == "dumpsys account" -> 0 to (if (googleOn) "ComponentInfo{com.google.android.gms/x.Auth}" else "")
                c.startsWith("dpm") -> dpm()
                else -> 1 to "?"
            }
        }
    }

    @Test fun turnsGoogleOffThenActivatesThenBackOn() {
        fake { 0 to "Success" }
        val store = Store(ctx)
        val (code, _) = ShizukuSetup.setDeviceOwnerPausingGoogle(ctx, store, setOf(0, 10))
        assertEquals(0, code)
        assertEquals(
            listOf(
                "pm disable-user --user 0 com.google.android.gms",
                "pm disable-user --user 10 com.google.android.gms",
                "dumpsys account",
                "dpm set-device-owner com.yogev.nightlock/.AdminReceiver",
                "pm enable --user 0 com.google.android.gms",
                "pm enable --user 10 com.google.android.gms",
            ),
            calls,
        )
        assertTrue(store.gmsOff.isEmpty())
    }

    @Test fun turnsGoogleBackOnWhenActivationFailsOrThrows() {
        fake { throw RuntimeException("shizuku died") }
        val store = Store(ctx)
        runCatching { ShizukuSetup.setDeviceOwnerPausingGoogle(ctx, store, setOf(0)) }
        assertEquals("pm enable --user 0 com.google.android.gms", calls.last())
        assertTrue(store.gmsOff.isEmpty())
    }

    /** Android's cached "has accounts" answer is stale until an account is added/removed. */
    @Test fun refreshesAndroidsAccountCacheThenRetries() {
        var nudged = false
        ShizukuSetup.nudge = { nudged = true; calls += "nudge" }
        fake {
            if (nudged) 0 to "Success"
            else 1 to "java.lang.IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device"
        }
        val (code, _) = ShizukuSetup.setDeviceOwnerPausingGoogle(ctx, Store(ctx), setOf(0))
        assertEquals(0, code)
        val dpm = "dpm set-device-owner com.yogev.nightlock/.AdminReceiver"
        assertEquals(listOf(dpm, "nudge", dpm), calls.filter { it == dpm || it == "nudge" })
        assertEquals("pm enable --user 0 com.google.android.gms", calls.last())
    }

    @Test fun nudgeAddsAndRemovesItsOwnAccount() {
        RefreshAuthenticatorService.nudge(ctx)
        assertEquals(0, android.accounts.AccountManager.get(ctx).accounts.size)
    }

    @Test fun remembersGoogleIsOffIfItCantBeTurnedBackOn() {
        fake { 0 to "Success" }
        val ok = ShizukuSetup.runner
        ShizukuSetup.runner = { cmd -> if (cmd[0] == "pm" && cmd[1] == "enable") 1 to "error" else ok(cmd) }
        val store = Store(ctx)
        ShizukuSetup.setDeviceOwnerPausingGoogle(ctx, store, setOf(0))
        assertEquals(setOf(0), store.gmsOff)
    }
}
