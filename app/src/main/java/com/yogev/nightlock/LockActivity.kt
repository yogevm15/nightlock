package com.yogev.nightlock

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yogev.nightlock.ui.Fmt
import com.yogev.nightlock.ui.NightLockTheme
import kotlinx.coroutines.delay

/** The full-screen "go to sleep" screen, pinned with lock-task mode. */
class LockActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Enforcer.isLocked(this)) { openRealLauncher(); release(); return }
        wakeForAlarm(intent)
        enableEdgeToEdge()
        setContent {
            NightLockTheme(dark = true) {
                // Allow list: no escape. Block list: back just goes to the home screen.
                BackHandler { if (Store(this).settings.blockMode) goHome() }
                LockScreen(
                    onEmergency = { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))) },
                    onUnlocked = ::release,
                    onHome = ::goHome,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        wakeForAlarm(intent)
    }

    /** A ringing alarm turns the screen on, so its Stop / Snooze buttons are right there. Only while it rings. */
    private fun wakeForAlarm(i: Intent?) {
        setTurnScreenOn(i?.getBooleanExtra(EXTRA_ALARM, false) == true && Policy.alarmRinging(this))
    }

    override fun onResume() {
        super.onResume()
        if (!Enforcer.isLocked(this)) { release(); return }
        // Lock-task (pinning) only in Maximum mode; without device owner it would show a "pin this app?" prompt.
        if (Policy.isOwner(this) && !Store(this).settings.blockMode) try { startLockTask() } catch (_: Exception) {}
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    /** Opened as the home screen with no lock on: hand over to the phone's real launcher, never a black screen. */
    private fun openRealLauncher() {
        if (intent?.hasCategory(Intent.CATEGORY_HOME) != true) return
        Policy.restoreLauncher(this)
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val other = packageManager.queryIntentActivities(home, 0)
            .map { it.activityInfo }.firstOrNull { it.packageName != packageName } ?: return
        try {
            startActivity(Intent(home).setClassName(other.packageName, other.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }

    private fun release() {
        if (Policy.isOwner(this)) try { stopLockTask() } catch (_: Exception) {}
        Policy.releaseLock(this)
        finish()
    }

    companion object {
        const val EXTRA_ALARM = "alarm"
    }
}

@Composable
internal fun LockScreen(onEmergency: () -> Unit, onUnlocked: () -> Unit, onHome: () -> Unit = {}) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val store = remember { Store(ctx) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var inCall by remember { mutableStateOf(Policy.inCall(ctx)) }
    var alarm by remember { mutableStateOf(Policy.alarmRinging(ctx)) }
    // An alarm can start or stop at any moment: follow audio playback instead of polling.
    androidx.compose.runtime.DisposableEffect(Unit) {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        val cb = object : android.media.AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>) {
                alarm = configs.any { it.audioAttributes.usage == android.media.AudioAttributes.USAGE_ALARM }
                if (!alarm) (ctx as? android.app.Activity)?.setTurnScreenOn(false)
            }
        }
        try { am?.registerAudioPlaybackCallback(cb, android.os.Handler(android.os.Looper.getMainLooper())) } catch (_: Exception) {}
        onDispose { try { am?.unregisterAudioPlaybackCallback(cb) } catch (_: Exception) {} }
    }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            if (!Enforcer.isLocked(ctx, now)) { onUnlocked(); break }
            inCall = Policy.inCall(ctx)
            delay(if (inCall) 1_000 else 5_000)
        }
    }
    val until = store.lockedUntil
    val start = Schedule.nextAt(until - 24 * 3_600_000L, store.settings.startMin).let {
        // Most recent window start before `until`.
        if (it >= until) it - 24 * 3_600_000L else it
    }
    val progress = ((now - start).toFloat() / (until - start).coerceAtLeast(1)).coerceIn(0f, 1f)

    Box(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(32.dp),
    ) {
        Column(
            Modifier.align(Alignment.Center).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painterResource(R.drawable.ic_bedtime), null,
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp),
            )
            Spacer(Modifier.height(24.dp))
            com.yogev.nightlock.ui.BigTime(
                Fmt.split(ctx, now),
                MaterialTheme.typography.displayLarge.copy(fontSize = 88.sp, lineHeight = 96.sp, fontWeight = FontWeight.Thin),
                MaterialTheme.typography.headlineSmall,
                Color.White,
            )
            val blockMode = store.settings.blockMode
            Text(if (blockMode) "Blocked for the night" else "Time to sleep",
                style = MaterialTheme.typography.headlineSmall, color = Color.White)
            if (blockMode) {
                val fg = GuardService.foreground
                val name = remember(fg) {
                    fg?.takeIf { it != ctx.packageName }?.let { com.yogev.nightlock.ui.Apps.label(ctx, it) }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    (name?.let { "$it is" } ?: "This app is") + " blocked during your night lock.",
                    style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.7f),
                )
            }
            Spacer(Modifier.height(40.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.width(240.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "Unlocks at ${Fmt.time(ctx, until)} · in ${Fmt.duration(until - now)}",
                style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.7f),
            )
        }
        // Block list: everything else works, so offer the way out instead of an app grid.
        val blockMode = store.settings.blockMode
        val apps = remember { if (blockMode) emptyList() else Policy.allowedPackages(ctx, store.settings) }
        val dialer = remember { Policy.dialerPackage(ctx) }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (apps.isNotEmpty()) {
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    apps.forEach { pkg ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.width(72.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable { com.yogev.nightlock.ui.launchApp(ctx, pkg) }
                                .padding(4.dp),
                        ) {
                            com.yogev.nightlock.ui.AppIcon(pkg, 48.dp)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                remember(pkg) { com.yogev.nightlock.ui.Apps.label(ctx, pkg) },
                                style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f),
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
            if (alarm) {
                // A ringing alarm can always be stopped (the clock app's own screen may not be able to show).
                Text("Alarm ringing", style = MaterialTheme.typography.titleMedium, color = Color.White)
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    androidx.compose.material3.Button(onClick = { Policy.alarmAction(ctx, snooze = false) }) { Text("Stop alarm") }
                    androidx.compose.material3.OutlinedButton(onClick = { Policy.alarmAction(ctx, snooze = true) }) { Text("Snooze") }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (inCall) {
                androidx.compose.material3.Button(onClick = { Policy.showCallScreen(ctx) }) {
                    Icon(Icons.Filled.Call, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Return to call")
                }
                Spacer(Modifier.height(12.dp))
            }
            if (blockMode) {
                androidx.compose.material3.Button(onClick = onHome) {
                    Icon(Icons.Filled.Home, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Go to home screen")
                }
            } else if (dialer != null) { // calls always work, even when the phone app isn't on the lock screen
                OutlinedButton(onClick = onEmergency) {
                    Icon(Icons.Filled.Call, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Emergency call")
                }
            }
        }
    }
}
