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

    @org.junit.Before fun fast() { ShizukuSetup.retryWindowMs = 3_000; ShizukuSetup.retryPauseMs = 10 }
    @After fun restore() {
        ShizukuSetup.runner = original; ShizukuSetup.nudge = originalNudge
        ShizukuSetup.retryWindowMs = 180_000; ShizukuSetup.retryPauseMs = 3_000
    }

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
                "dpm set-device-owner com.yogev.nightlock/.AdminReceiver",
                "pm enable --user 0 com.google.android.gms",
                "pm enable --user 10 com.google.android.gms",
            ),
            calls.filter { it != "dumpsys account" },
        )
        assertTrue(store.paused.isEmpty())
    }

    @Test fun turnsGoogleBackOnWhenActivationFailsOrThrows() {
        fake { throw RuntimeException("shizuku died") }
        val store = Store(ctx)
        runCatching { ShizukuSetup.setDeviceOwnerPausingGoogle(ctx, store, setOf(0)) }
        assertEquals("pm enable --user 0 com.google.android.gms", calls.last())
        assertTrue(store.paused.isEmpty())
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

    /** After Play services is off, another Google app still owns Google accounts: pause it too. */
    @Test fun pausesOtherGoogleAppsThatStillOwnAccounts() {
        val off = mutableSetOf<String>()
        ShizukuSetup.runner = { cmd ->
            val c = cmd.joinToString(" "); calls += c
            when {
                c.startsWith("pm disable-user") -> { off += cmd.last(); 0 to "" }
                c.startsWith("pm enable") -> { off -= cmd.last(); 0 to "" }
                c == "dumpsys account" -> 0 to buildString {
                    appendLine("User UserInfo{0:Owner:c13}:")
                    appendLine("  Accounts: 1")
                    appendLine("    Account {name=me@gmail.com, type=com.google}")
                    appendLine("  RegisteredServicesCache: services")
                    appendLine("    ServiceInfo: AuthenticatorDescription {type=com.yogev.nightlock.setup}, ComponentInfo{com.yogev.nightlock/x.R}, uid 1")
                    if ("com.google.android.gms" !in off)
                        appendLine("    ServiceInfo: AuthenticatorDescription {type=com.google}, ComponentInfo{com.google.android.gms/x.A}, uid 2")
                    else if ("com.google.android.gsf" !in off)
                        appendLine("    ServiceInfo: AuthenticatorDescription {type=com.google}, ComponentInfo{com.google.android.gsf/x.A}, uid 3")
                }
                c.startsWith("dpm") -> if (off.size == 2) 0 to "Success" else 255 to "java.lang.RuntimeException: Can't set package"
                else -> 1 to "?"
            }
        }
        val store = Store(ctx)
        val (code, _) = ShizukuSetup.setDeviceOwnerPausingGoogle(ctx, store, setOf(0))
        assertEquals(0, code)
        assertTrue("pm disable-user --user 0 com.google.android.gsf" in calls)
        assertTrue(off.isEmpty())
        assertTrue(store.paused.isEmpty())
    }

    @Test fun saysWhichAccountsAreStillCountedWhenItFails() {
        ShizukuSetup.nudge = {}
        ShizukuSetup.runner = { cmd ->
            when (cmd.joinToString(" ")) {
                "dumpsys account" -> 0 to """
User UserInfo{0:Owner:c13}:
  Accounts: 1
    Account {name=someone, type=com.example}
  RegisteredServicesCache: services
    ServiceInfo: AuthenticatorDescription {type=com.example}, ComponentInfo{com.example.app/x.A}, uid 5
""".trimIndent()
                else -> if (cmd[0] == "dpm") 255 to "java.lang.RuntimeException: Can't set package" else 0 to ""
            }
        }
        val (_, out) = ShizukuSetup.setDeviceOwner(ctx)
        assertTrue(out, out.startsWith(ShizukuSetup.STILL_VISIBLE))
        assertTrue(out, "someone (com.example) · app: com.example.app" in out)
    }

    /** Android's check waits on an app that never answers: don't trigger/retry until it's done. */
    @Test fun waitsWhileAndroidsAccountCheckIsPending() {
        var pendingPolls = 3
        var nudged = false
        ShizukuSetup.nudge = { nudged = true; calls += "nudge" }
        ShizukuSetup.runner = { cmd ->
            val c = cmd.joinToString(" "); calls += c
            when {
                c == "dumpsys account" -> 0 to (if (pendingPolls-- > 0)
                    "    Session: expectLaunch false, connected true, hasFeatures, Account {name=x, type=com.whatsapp}, android.account.DEVICE_OR_PROFILE_OWNER_ALLOWED\n" +
                    "    ServiceInfo: AuthenticatorDescription {type=com.whatsapp}, ComponentInfo{com.whatsapp/x.A}, uid 1"
                    else "")
                c.startsWith("dpm") -> if (nudged) 0 to "Success" else 255 to "Can't set package"
                else -> 0 to ""
            }
        }
        val (code, _) = ShizukuSetup.setDeviceOwner(ctx)
        assertEquals(0, code)
        assertTrue("am force-stop com.whatsapp" in calls)
        // The nudge only happens after the pending check is gone.
        val firstNudge = calls.indexOf("nudge")
        assertTrue(calls.subList(0, firstNudge).count { it == "dumpsys account" } >= 3)
    }

    @Test fun remembersGoogleIsOffIfItCantBeTurnedBackOn() {
        fake { 0 to "Success" }
        val ok = ShizukuSetup.runner
        ShizukuSetup.runner = { cmd -> if (cmd[0] == "pm" && cmd[1] == "enable") 1 to "error" else ok(cmd) }
        val store = Store(ctx)
        ShizukuSetup.setDeviceOwnerPausingGoogle(ctx, store, setOf(0))
        assertEquals(setOf("0:com.google.android.gms"), store.paused)
    }
}
