package com.yogev.nightlock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Debug builds only. Drives the real code paths from adb for the emulator e2e test:
 *   am broadcast -a com.yogev.nightlock.TEST -p com.yogev.nightlock --es settings '<json>' --ez configured true
 *   am broadcast -a com.yogev.nightlock.TEST -p com.yogev.nightlock --ez tick true
 * Prints the resulting state to logcat (tag NightLockTest) and as the broadcast result data.
 */
class TestHookReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val st = Store(ctx)
        intent.getStringExtra("settings")?.let { st.settings = Settings.fromJson(it) }
        intent.getStringExtra("pending")?.let { st.pending = Settings.fromJson(it) }
        if (intent.hasExtra("pendingApplyAt")) st.pendingApplyAt = intent.getLongExtra("pendingApplyAt", 0)
        if (intent.hasExtra("configured")) st.configured = intent.getBooleanExtra("configured", false)
        if (intent.hasExtra("deactivateAt")) st.deactivateAt = intent.getLongExtra("deactivateAt", 0)
        if (intent.hasExtra("lockedUntil")) st.lockedUntil = intent.getLongExtra("lockedUntil", 0)
        if (intent.getBooleanExtra("remove", false)) Policy.removeEverything(ctx)
        if (intent.getBooleanExtra("removeAdmin", false)) runCatching { Policy.dpm(ctx).removeActiveAdmin(Policy.admin(ctx)) }
        if (intent.getBooleanExtra("tick", false)) Enforcer.tick(ctx)
        if (intent.getBooleanExtra("start", false)) EnforcerService.start(ctx)
        val now = System.currentTimeMillis()
        val state = "locked=${st.lockedUntil > now} lockedUntil=${st.lockedUntil} now=$now owner=${Policy.isOwner(ctx)} " +
            "configured=${st.configured} pending=${st.pending != null} suspended=${st.suspended} " +
            "fix=${st.lastFixLat},${st.lastFixLon}@${st.lastFixTime}"
        Log.i("NightLockTest", state)
        resultData = state
    }
}
