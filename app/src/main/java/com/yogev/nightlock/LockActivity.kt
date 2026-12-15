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
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
        if (!Enforcer.isLocked(this)) { finish(); return }
        enableEdgeToEdge()
        setContent {
            NightLockTheme(dark = true) {
                BackHandler { /* no escape */ }
                LockScreen(
                    onEmergency = { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))) },
                    onUnlocked = ::release,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!Enforcer.isLocked(this)) { release(); return }
        // Lock-task (pinning) only in Maximum mode; without device owner it would show a "pin this app?" prompt.
        if (Policy.isOwner(this)) try { startLockTask() } catch (_: Exception) {}
    }

    private fun release() {
        if (Policy.isOwner(this)) try { stopLockTask() } catch (_: Exception) {}
        Policy.releaseLock(this)
        finish()
    }
}

@Composable
internal fun LockScreen(onEmergency: () -> Unit, onUnlocked: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val store = remember { Store(ctx) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            if (!Enforcer.isLocked(ctx, now)) { onUnlocked(); break }
            delay(5_000)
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
            Text("Time to sleep", style = MaterialTheme.typography.headlineSmall, color = Color.White)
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
        val apps = remember { Policy.allowedPackages(ctx, store.settings) }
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
            if (dialer != null && dialer in apps) {
                OutlinedButton(onClick = onEmergency) {
                    Icon(Icons.Filled.Call, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Emergency call")
                }
            }
        }
    }
}
