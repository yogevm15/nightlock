package com.yogev.nightlock

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.yogev.nightlock.ui.Fmt
import com.yogev.nightlock.ui.NightLockTheme
import android.widget.Toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Enforcer.isLocked(this)) {
            startActivity(Intent(this, LockActivity::class.java)); finish(); return
        }
        EnforcerService.start(this)
        // Retry turning back on apps that were turned off during setup, if an earlier attempt failed.
        if (Policy.isOwner(this) && Store(this).tempRemoved.isNotEmpty() &&
            ShizukuSetup.state() == ShizukuSetup.State.READY) Thread { restoreTempRemoved(Store(this)) }.start()
        enableEdgeToEdge()
        setContent { NightLockTheme { MainScreen() } }
    }
}

/** Everything the screen shows, read fresh from [Store] every couple of seconds. */
private data class Snap(
    val now: Long,
    val owner: Boolean,
    val configured: Boolean,
    val active: Settings,
    val pending: Settings?,
    val pendingAt: Long,
    val deactivateAt: Long,
    val fixTime: Long,
    /** The place you're in (else the nearest one) and the distance to its center. */
    val nearest: Pair<Place, Float>?,
    /** Distance to each place's center (empty without a fix). */
    val distances: Map<Place, Float>,
    val atHome: Boolean,
    val std: Protection.Standard,
    val autoTimeOff: Boolean,
    val locationOff: Boolean,
) {
    /** Protected in either mode. */
    val protected get() = owner || std.complete
}

private fun snap(ctx: android.content.Context): Snap {
    val st = Store(ctx); val now = System.currentTimeMillis(); val s = st.settings
    val dist = Enforcer.nearest(st, s)
    val all = if (st.lastFixTime > 0) Enforcer.distances(st, s).toMap() else emptyMap()
    return Snap(
        now, Policy.isOwner(ctx), st.configured, s, st.pending, st.pendingApplyAt, st.deactivateAt,
        st.lastFixTime, dist, all, Enforcer.atHome(st, s, now),
        Protection.standard(ctx), Protection.autoTimeOff(ctx), Protection.locationOff(ctx),
    )
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MainScreen() {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var refreshKey by remember { mutableIntStateOf(0) }
    var s by remember { mutableStateOf(snap(ctx)) }
    LaunchedEffect(refreshKey) {
        while (true) { s = snap(ctx); delay(2_000) }
    }
    fun reload() { refreshKey++ }
    fun toast(msg: String) = scope.launch { snackbar.showSnackbar(msg) }

    // Draft = what's in the editor. Starts from the pending change (if any) so you can keep editing it.
    val baseline = s.pending ?: s.active
    var draft by remember { mutableStateOf(baseline) }
    LaunchedEffect(baseline) { draft = baseline }
    val dirty = draft != baseline || !s.configured

    // Permissions (as device owner they're granted automatically; this covers the pre-setup phase).
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        EnforcerService.start(ctx); reload()
    }
    LaunchedEffect(Unit) {
        val need = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
            .filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) permLauncher.launch(need.toTypedArray())
    }

    var confirmSave by remember { mutableStateOf(false) }
    var confirmLockNow by remember { mutableStateOf<Long?>(null) }
    /** When saving now would start a lock right away: the time it would end. Else null. */
    fun locksNow(): Long? {
        val now = System.currentTimeMillis()
        if (Enforcer.isLocked(ctx, now)) return null
        val after = if (!store.configured || store.settings.cooldownHours == 0) draft else Changes.immediatePart(store.settings, draft)
        val home = Enforcer.atHome(store, after, now) || (!Policy.isOwner(ctx) && Protection.locationOff(ctx))
        return if (Schedule.inWindow(now, after) && home) Schedule.nextAt(now, after.endMin) else null
    }
    fun doSave() {
        val now = System.currentTimeMillis()
        val cd = store.settings.cooldownHours
        if (!store.configured || cd == 0) {
            store.settings = draft; store.configured = true; store.pending = null; store.pendingApplyAt = 0
            toast("Saved. Your schedule is active.")
        } else {
            val active = store.settings
            val immediate = Changes.immediatePart(active, draft)
            val removedNow = immediate != active
            store.settings = immediate
            if (!Changes.needsCooldown(active, draft)) {
                store.pending = null; store.pendingApplyAt = 0
                toast("Saved")
            } else {
                store.pending = draft; store.pendingApplyAt = now + cd * 3_600_000L
                toast((if (removedNow) "Removed apps right away. " else "") +
                    "The rest applies ${Fmt.dayTime(ctx, store.pendingApplyAt)}")
            }
        }
        Enforcer.tick(ctx); reload()
    }

    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = { LargeTopAppBar(title = { Text("NightLock") }, scrollBehavior = scroll) },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            AnimatedVisibility(dirty && draft.hasHome) {
                Surface(tonalElevation = 3.dp, shadowElevation = 8.dp) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val cd = s.active.cooldownHours
                        val delayed = s.configured && cd > 0 && Changes.needsCooldown(s.active, draft)
                        Text(
                            if (!delayed) "Applies right away" else "Applies in ${Fmt.hours(cd)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (s.configured) TextButton(onClick = { draft = baseline }) { Text("Discard") }
                        Button(enabled = draft.startMin != draft.endMin, onClick = {
                            val until = locksNow()
                            when {
                                until != null -> confirmLockNow = until
                                delayed -> confirmSave = true
                                else -> doSave()
                            }
                        }) {
                            Text(if (!s.configured) "Activate" else "Save")
                        }
                    }
                }
            }
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CrashCard()
            StatusCard(s)
            if (!s.protected) SetupCard(s, onDone = { reload(); toast("Protection is on") })
            if (s.protected && !s.owner && s.configured && s.autoTimeOff) TamperCard()
            // Android turns automatic date & time off when a device owner is removed; say so until it's back on.
            else if (!s.owner && s.autoTimeOff) TamperCard(blocking = false)
            if (s.owner) StillOffCard(store, toast = { toast(it) })
            if (s.protected && !s.owner && !NotificationGuard.enabled(ctx) && !store.notifAccessDismissed)
                NotificationAccessCard(onDismiss = { store.notifAccessDismissed = true; reload() })
            if (s.pending != null) PendingCard(s) {
                store.pending = null; store.pendingApplyAt = 0; reload(); toast("Scheduled change cancelled")
            }
            ScheduleCard(draft) { draft = it }
            PlacesCard(draft, s, onChange = { draft = it }, toast = { toast(it) })
            com.yogev.nightlock.ui.AppsCard(
                draft = draft, active = s.active, pending = s.pending, pendingAt = s.pendingAt,
                cooldownApplies = s.configured && s.active.cooldownHours > 0,
                unsuspendable = if (s.owner) store.unsuspendable else emptySet(),
            ) { draft = it }
            RulesCard(draft) { draft = it }
            if (s.protected && s.configured) RemoveCard(s, store, reload = ::reload, toast = { toast(it) })
            Spacer(Modifier.height(24.dp))
        }
    }

    confirmLockNow?.let { until ->
        AlertDialog(
            onDismissRequest = { confirmLockNow = null },
            icon = { Icon(Icons.Filled.Warning, null) },
            title = { Text("This locks your phone now") },
            text = {
                Text(
                    "It's night and you're at one of your places, so the lock starts as soon as you save and lasts " +
                        "until ${Fmt.time(ctx, until)} (in ${Fmt.duration(until - System.currentTimeMillis())}). " +
                        "There's no way to end it early" + (if (draft.unlockOnLeave) " except leaving the place." else ".")
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmLockNow = null
                    val cd = store.settings.cooldownHours
                    if (store.configured && cd > 0 && Changes.needsCooldown(store.settings, draft)) confirmSave = true else doSave()
                }) { Text("Lock now") }
            },
            dismissButton = { TextButton(onClick = { confirmLockNow = null }) { Text("Cancel") } },
        )
    }

    if (confirmSave) AlertDialog(
        onDismissRequest = { confirmSave = false },
        icon = { Icon(Icons.Filled.DateRange, null) },
        title = { Text("Schedule this change?") },
        text = {
            Text(
                "To stop late-night bargaining, changes take effect after the ${Fmt.hours(s.active.cooldownHours)} cool-down " +
                    "(${Fmt.dayTime(ctx, System.currentTimeMillis() + s.active.cooldownHours * 3_600_000L)}). " +
                    "You can cancel it any time before then."
            )
        },
        confirmButton = { Button(onClick = { confirmSave = false; doSave() }) { Text("Schedule") } },
        dismissButton = { TextButton(onClick = { confirmSave = false }) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------- status

@Composable
private fun StatusCard(s: Snap) {
    val ctx = LocalContext.current
    val a = s.active
    val inWindow = Schedule.inWindow(s.now, a)
    data class St(val icon: ImageVector?, val moon: Boolean, val title: String, val body: String, val bg: Color, val fg: Color)
    val cs = MaterialTheme.colorScheme
    val st = when {
        !s.protected -> St(Icons.Filled.Warning, false, "Protection is off",
            "Finish setup below. Until then NightLock can be bypassed.", cs.errorContainer, cs.onErrorContainer)
        !s.configured || !a.hasHome -> St(Icons.Filled.Info, false, "Almost there",
            "Pick your bedtime and set your home location, then tap Activate.", cs.secondaryContainer, cs.onSecondaryContainer)
        inWindow -> St(null, true, "Bedtime now",
            if (s.atHome || (!s.owner && s.locationOff)) "Locking…" else "The phone locks as soon as you get home.",
            cs.tertiaryContainer, cs.onTertiaryContainer)
        else -> {
            val next = Schedule.nextAt(s.now, a.startMin)
            St(null, true, (if (a.blockMode) "Blocks apps tonight at " else "Locks tonight at ") + Fmt.minute(ctx, a.startMin),
                "If you're home · in ${Fmt.duration(next - s.now)} · unlocks at ${Fmt.minute(ctx, a.endMin)}",
                cs.primaryContainer, cs.onPrimaryContainer)
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = st.bg, contentColor = st.fg)) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Surface(shape = CircleShape, color = st.fg.copy(alpha = 0.12f), contentColor = st.fg) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    if (st.moon) Icon(painterResource(R.drawable.ic_bedtime), null)
                    else Icon(st.icon!!, null)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(st.title, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(st.body, style = MaterialTheme.typography.bodyMedium)
            if (s.protected) {
                Spacer(Modifier.height(8.dp))
                Text(if (s.owner) "Maximum protection" else "Standard protection",
                    style = MaterialTheme.typography.labelMedium, color = st.fg.copy(alpha = 0.75f))
            }
            if (s.configured && a.hasHome) {
                Spacer(Modifier.height(12.dp))
                val loc = when {
                    !s.owner && s.locationOff -> "Location is off. NightLock assumes you're home"
                    s.fixTime == 0L -> "Waiting for GPS…"
                    s.atHome -> "At " + (s.nearest?.let { (p, d) -> "${p.name} · ${Fmt.distance(d)} from center" } ?: "home")
                    s.nearest != null -> "Away · ${Fmt.distance(s.nearest.second)} from ${s.nearest.first.name}"
                    else -> "Location unknown"
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.LocationOn, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(loc, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- crash report

@Composable
private fun CrashCard() {
    val ctx = LocalContext.current
    val file = remember { NightLockApp.crashFile(ctx) }
    var report by remember { mutableStateOf(if (file.exists()) file.readText() else null) }
    val text = report ?: return
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text("NightLock crashed last time", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(text.lineSequence().drop(3).firstOrNull { it.isNotBlank() } ?: "",
                style = MaterialTheme.typography.bodySmall, maxLines = 3)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    ctx.startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "NightLock crash report")
                            .putExtra(Intent.EXTRA_TEXT, text), "Share crash report"))
                }) { Text("Share report") }
                TextButton(onClick = { file.delete(); report = null }) { Text("Dismiss") }
            }
        }
    }
}

// ---------------------------------------------------------------- setup

@Composable
private fun SetupCard(s: Snap, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val hasWorkProfile = remember {
        ctx.getSystemService(android.os.UserManager::class.java).userProfiles.size > 1
    }
    var maximum by remember { mutableStateOf(false) }
    SectionCard("Set up protection", Icons.Filled.Lock) {
        Text("Choose how strongly NightLock protects your phone. You can switch later.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        ModeOption(
            selected = !maximum, onClick = { maximum = false },
            title = "Standard", badge = if (hasWorkProfile) "Works with your work profile" else "Recommended",
            body = "Quick setup inside the app. Works with a work profile. Someone determined could get around it " +
                "by rebooting into safe mode.",
        )
        Spacer(Modifier.height(8.dp))
        ModeOption(
            selected = maximum, onClick = { maximum = true },
            title = "Maximum", badge = null,
            body = "Can't be bypassed or uninstalled. Needs Shizuku or a computer, and all accounts removed during " +
                "setup. Android doesn't allow a work profile in this mode.",
        )
        if (maximum) MaximumSetup(onDone) else StandardSetup(s)
    }
}

@Composable
private fun ModeOption(selected: Boolean, onClick: () -> Unit, title: String, badge: String?, body: String) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, shape = MaterialTheme.shapes.large,
        color = if (selected) cs.secondaryContainer else cs.surfaceContainerHigh,
        contentColor = if (selected) cs.onSecondaryContainer else cs.onSurface,
        border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, cs.primary) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp)) {
            androidx.compose.material3.RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(12.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    badge?.let {
                        Spacer(Modifier.width(8.dp))
                        Surface(shape = CircleShape, color = cs.primary, contentColor = cs.onPrimary) {
                            Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(8.dp, 2.dp))
                        }
                    }
                }
                Text(body, style = MaterialTheme.typography.bodySmall,
                    color = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StandardSetup(s: Snap) {
    val ctx = LocalContext.current
    val fineGranted = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val bgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val fineLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.values.any { g -> g }) bgLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }
    fun appInfo() = ctx.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))

    CheckStep(1, s.std.backgroundLocation, "Location: Allow all the time",
        "So NightLock knows you're home at night, even when the app is closed.") {
        FilledTonalButton(onClick = {
            if (!fineGranted) fineLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            else bgLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }) { Text("Allow location") }
    }
    CheckStep(2, s.std.accessibility, "Allow restricted settings",
        "Android blocks accessibility for apps installed outside the Play Store. Open App info, tap ⋮ (top right), " +
            "then Allow restricted settings. If you don't see ⋮, skip this step.") {
        OutlinedButton(onClick = ::appInfo) { Text("Open App info") }
    }
    CheckStep(3, s.std.accessibility, "Turn on NightLock in Accessibility",
        "Under Downloaded apps (or Installed apps) → NightLock → On. This is what keeps other apps closed during a lock.") {
        FilledTonalButton(onClick = { ctx.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
            Text("Open Accessibility")
        }
    }
    CheckStep(4, s.std.admin, "Activate device admin", "Stops NightLock from being uninstalled.") {
        FilledTonalButton(onClick = {
            ctx.startActivity(Intent(android.app.admin.DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(android.app.admin.DevicePolicyManager.EXTRA_DEVICE_ADMIN, Policy.admin(ctx))
                .putExtra(android.app.admin.DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Stops NightLock from being uninstalled. You can remove it from the app after the cool-down."))
        }) { Text("Activate") }
    }
    CheckStep(5, s.std.battery, "Let NightLock run in the background", "Optional, but stops Android from pausing it overnight.") {
        OutlinedButton(onClick = {
            ctx.startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
        }) { Text("Allow") }
    }
    CheckStep(6, NotificationGuard.enabled(ctx), "Hide notifications of locked apps",
        "Optional. During a lock, notifications from apps you can't use are held back until the lock ends, " +
            "so they can't be read or answered from the notification shade.") {
        OutlinedButton(onClick = { ctx.openNotificationAccessImpl() }) { Text("Allow notification access") }
    }
}

private fun android.content.Context.openNotificationAccessImpl() {
    val detail = Intent("android.settings.NOTIFICATION_LISTENER_DETAIL_SETTINGS")
        .putExtra("android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME",
            android.content.ComponentName(this, NotificationGuard::class.java).flattenToString())
    try { startActivity(detail) } catch (_: Exception) {
        try { startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) } catch (_: Exception) {}
    }
}

/** Standard mode, already protected, notification access not given: offer it once (it's optional). */
@Composable
private fun NotificationAccessCard(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    SectionCard("Hide notifications of locked apps", painter = R.drawable.ic_bedtime) {
        Text("Optional. With notification access, NightLock holds back notifications from apps you can't use during " +
            "a lock until it ends, so they can't be read or answered from the notification shade.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { ctx.openNotificationAccessImpl() }) { Text("Allow notification access") }
            TextButton(onClick = onDismiss) { Text("Not now") }
        }
    }
}

@Composable
private fun CheckStep(n: Int, done: Boolean, title: String, body: String, action: @Composable () -> Unit) {
    Row(Modifier.padding(top = 16.dp)) {
        Surface(
            shape = CircleShape,
            color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = if (done) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        ) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                if (done) Icon(Icons.Filled.Check, "Done", Modifier.size(18.dp))
                else Text("$n", style = MaterialTheme.typography.labelLarge)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!done) { Spacer(Modifier.height(8.dp)); action() }
        }
    }
}

@Composable
private fun TamperCard(blocking: Boolean = true) {
    val ctx = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text("Automatic date & time is off", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                if (blocking) "Changing the clock could skip the night lock, so other apps are blocked until you turn automatic " +
                    "date & time (and time zone) back on."
                else "Turn automatic date & time and time zone back on, so your clock stays right. (Android switches them " +
                    "off when NightLock's Maximum protection is removed.)",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(onClick = { ctx.startActivity(Intent(AndroidSettings.ACTION_DATE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                Text("Open date & time settings")
            }
        }
    }
}

@Composable
private fun MaximumSetup(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    var method by remember { mutableIntStateOf(0) }
    var shizuku by remember { mutableStateOf(ShizukuSetup.state()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var accountsBlocking by remember { mutableStateOf(false) }
    val cmd = "adb shell dpm set-device-owner ${ctx.packageName}/.AdminReceiver"

    /** [googleUsers]: users on which to turn Google Play services off for the few seconds activation takes. */
    fun activate(googleUsers: Set<Int> = emptySet()) {
        busy = true; error = null
        Thread {
            val (code, out) = try {
                if (googleUsers.isEmpty()) ShizukuSetup.setDeviceOwner(ctx)
                else ShizukuSetup.setDeviceOwnerPausingGoogle(ctx, Store(ctx), googleUsers)
            } catch (e: Exception) { -1 to e.toString() }
            val googleLeftOff = Store(ctx).paused.isNotEmpty()
            scope.launch {
                busy = false
                if (googleLeftOff) Toast.makeText(ctx, "Couldn't turn Google apps back on yet. " +
                    "NightLock retries when it opens; or Settings → Apps → Google Play services → Enable.", Toast.LENGTH_LONG).show()
                if (Policy.isOwner(ctx)) {
                    Policy.applyBaseline(ctx); EnforcerService.start(ctx)
                    // Turn back on any apps turned off to clear hidden accounts.
                    Thread {
                        val left = restoreTempRemoved(Store(ctx))
                        if (left.isNotEmpty()) scope.launch {
                            Toast.makeText(ctx, "Couldn't turn back on: " +
                                left.joinToString { com.yogev.nightlock.ui.Apps.label(ctx, it.substringAfter(':')) } +
                                ". NightLock retries next time you open it.", Toast.LENGTH_LONG).show()
                        }
                    }.start()
                    accountsBlocking = false
                    onDone()
                } else {
                    accountsBlocking = out.contains("account", true)
                    error = when {
                        out.startsWith(ShizukuSetup.STILL_VISIBLE) -> out
                        accountsBlocking -> "Android still sees accounts on this phone. They're listed below."
                        else -> "dpm exit $code: ${out.ifBlank { "no output" }}"
                    }
                }
            }
        }.start()
    }

    DisposableEffect(Unit) {
        val perm = Shizuku.OnRequestPermissionResultListener { code, res ->
            shizuku = ShizukuSetup.state()
            if (code == ShizukuSetup.REQ && res == PackageManager.PERMISSION_GRANTED) scope.launch { activate() }
        }
        val bind = Shizuku.OnBinderReceivedListener { shizuku = ShizukuSetup.state() }
        val dead = Shizuku.OnBinderDeadListener { shizuku = ShizukuSetup.state() }
        Shizuku.addRequestPermissionResultListener(perm)
        Shizuku.addBinderReceivedListenerSticky(bind)
        Shizuku.addBinderDeadListener(dead)
        onDispose {
            Shizuku.removeRequestPermissionResultListener(perm)
            Shizuku.removeBinderReceivedListener(bind)
            Shizuku.removeBinderDeadListener(dead)
        }
    }

    Column {
        Step(1, "Remove all accounts", "Android only allows this on a phone with no accounts. Your data stays.") {
            OutlinedButton(onClick = { ctx.startActivity(Intent(AndroidSettings.ACTION_SYNC_SETTINGS)) }) {
                Text("Open account settings")
            }
        }
        Step(2, "Make NightLock device owner", null) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Shizuku", "Computer (adb)").forEachIndexed { i, l ->
                    SegmentedButton(
                        selected = method == i, onClick = { method = i },
                        shape = SegmentedButtonDefaults.itemShape(i, 2),
                    ) { Text(l) }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (method == 0) {
                val (label, action) = when (shizuku) {
                    ShizukuSetup.State.NOT_RUNNING -> "Shizuku isn't running. Start it with Wireless debugging." to null
                    ShizukuSetup.State.NO_PERMISSION -> "Shizuku is running. NightLock needs its permission." to "grant"
                    ShizukuSetup.State.READY -> "Shizuku is ready." to "go"
                }
                Text(label, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (action == null) {
                        FilledTonalButton(onClick = {
                            val i = ctx.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
                            ctx.startActivity(i)
                        }) { Text("Open Shizuku") }
                        TextButton(onClick = { shizuku = ShizukuSetup.state() }) { Text("Check again") }
                    } else {
                        Button(enabled = !busy, onClick = {
                            if (action == "grant") ShizukuSetup.requestPermission() else activate()
                        }) {
                            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Text(if (action == "grant") "Grant & activate" else "Activate protection")
                        }
                    }
                }
            } else {
                Text("Connect the phone with USB debugging on, then run:", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                        Text(cmd, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f).padding(vertical = 8.dp))
                        IconButton(onClick = {
                            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("adb", cmd))) }
                        }) { Icon(Icons.Filled.Share, "Copy") }
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { if (Policy.isOwner(ctx)) onDone() else error = "Not device owner yet." }) {
                    Text("I ran it, check")
                }
            }
            if (busy) {
                Spacer(Modifier.height(8.dp))
                Text("Activating… If Android is still re-checking accounts this can take up to 3 minutes. Keep NightLock open.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (shizuku == ShizukuSetup.State.READY) TextButton(onClick = {
                    Thread {
                        val report = ShizukuSetup.diagnostics(ctx)
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("NightLock details", report)))
                            Toast.makeText(ctx, "Copied. Paste it to the developer.", Toast.LENGTH_SHORT).show()
                        }
                    }.start()
                }) { Text("Copy details") }
            }
            if ((accountsBlocking || Store(ctx).tempRemoved.isNotEmpty()) && shizuku == ShizukuSetup.State.READY) {
                Spacer(Modifier.height(12.dp))
                HiddenAccounts(busy = busy, onRetry = { activate(it) })
            }
        }
        Step(3, "Add your accounts back", "Do this after protection shows as on. A work profile can't be added back in this mode.", content = null)
    }
}

/**
 * Lists every account Android still counts (all users, including hidden ones Settings doesn't show)
 * and lets you temporarily remove the owning app (data kept) or open account settings.
 */
/** Re-enables every app NightLock turned off during setup. Returns the entries that failed (kept for retry). */
internal fun restoreTempRemoved(store: Store): Set<String> {
    val left = store.tempRemoved.filter { e ->
        val (u, p) = e.split(':', limit = 2)
        runCatching { ShizukuSetup.restore(u.toInt(), p).first != 0 }.getOrDefault(true)
    }.toSet()
    store.tempRemoved = left
    return left
}

@Composable
private fun HiddenAccounts(busy: Boolean, onRetry: (googleUsers: Set<Int>) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { Store(ctx) }
    var accounts by remember { mutableStateOf<List<ShizukuSetup.FoundAccount>?>(null) }
    var removed by remember { mutableStateOf(store.tempRemoved) }
    var working by remember { mutableStateOf<String?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var pauseGoogle by remember { mutableStateOf(false) }
    var confirmGoogle by remember { mutableStateOf(false) }

    fun scan() {
        accounts = null; scanError = null
        Thread {
            val r = try { ShizukuSetup.accounts() to null } catch (e: Exception) { null to e.toString() }
            scope.launch { accounts = r.first ?: emptyList(); scanError = r.second }
        }.start()
    }
    LaunchedEffect(Unit) { scan() }

    if (confirmGoogle) AlertDialog(
        onDismissRequest = { confirmGoogle = false },
        title = { Text("Keep Google accounts?") },
        text = {
            Text(
                "When you tap Activate protection, NightLock turns Google Play services off for a few seconds, " +
                    "becomes device owner, and turns it straight back on. Your Google accounts stay signed in.\n\n" +
                    "While it's off, Android treats the Google accounts as gone, so contacts and calendars from " +
                    "Google are cleared and download again afterwards. Changes that haven't synced yet can be lost. " +
                    "Google apps may show errors for a moment.\n\n" +
                    "If anything goes wrong, NightLock turns Play services back on next time it opens. You can also " +
                    "do it in Settings → Apps → Google Play services → Enable."
            )
        },
        confirmButton = { Button(onClick = { pauseGoogle = true; confirmGoogle = false }) { Text("Keep accounts") } },
        dismissButton = { TextButton(onClick = { confirmGoogle = false }) { Text("Cancel") } },
    )

    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Accounts still on this phone", style = MaterialTheme.typography.titleSmall)
            Text(
                "Includes hidden ones that Settings → Accounts doesn't show, and accounts in other spaces " +
                    "(Private space, dual apps). Every one of them has to go.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            val list = accounts
            when {
                list == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                scanError != null -> Text("Couldn't list accounts: $scanError", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                list.all { pauseGoogle && it.pkg == ShizukuSetup.GMS } -> Text(
                    if (list.isEmpty()) "No accounts left. Tap Activate protection again."
                    else "Only Google accounts left, and they're handled. Tap Activate protection.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            list.orEmpty().groupBy { it.userId to it.pkg }.forEach { (key, accs) ->
                val (userId, pkg) = key
                val label = remember(pkg) { pkg?.let { com.yogev.nightlock.ui.Apps.label(ctx, it) } ?: "Unknown app" }
                // Android 17+ counts the accounts of turned-off apps, so "Keep" (pausing Play services) can't work there.
                val keepWorks = android.os.Build.VERSION.SDK_INT < 37
                val core = pkg == null || pkg in ShizukuSetup.CORE_PACKAGES || (pkg == ShizukuSetup.GMS && !keepWorks)
                val google = pkg == ShizukuSetup.GMS && keepWorks
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { com.yogev.nightlock.ui.AppIcon(pkg) },
                    supportingContent = {
                        Text(
                            accs.joinToString("\n") { it.name } +
                                (if (userId != 0) "\nIn another space: ${accs.first().userName.ifBlank { "user $userId" }}" else "") +
                                (if (core) "\nRemove it in Settings → Accounts" +
                                    (if (userId != 0) " inside that space" else "") else "") +
                                (if (google && pauseGoogle) "\n✓ Kept. Google Play services is turned off for a few seconds while activating."
                                    else if (google) "\nYou can keep these: tap Keep." else ""),
                        )
                    },
                    trailingContent = {
                        if (working == "$userId:$pkg") CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else if (google) {
                            if (pauseGoogle) TextButton(onClick = { pauseGoogle = false }) { Text("Undo") }
                            else TextButton(onClick = { confirmGoogle = true }) { Text("Keep") }
                        } else if (core) TextButton(onClick = { ctx.startActivity(Intent(AndroidSettings.ACTION_SYNC_SETTINGS)) }) {
                            Text("Settings")
                        } else TextButton(onClick = {
                            working = "$userId:$pkg"
                            Thread {
                                val (code, out) = ShizukuSetup.removeTemporarily(userId, pkg)
                                if (code == 0) store.tempRemoved = store.tempRemoved + "$userId:$pkg"
                                scope.launch {
                                    working = null; removed = store.tempRemoved
                                    if (code != 0) scanError = "Couldn't turn off $label: $out"
                                    scan()
                                }
                            }.start()
                        }) { Text("Turn off for now") }
                    },
                ) { Text(label) }
            }
            if (removed.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Turned off for now (nothing deleted): " + removed.joinToString { com.yogev.nightlock.ui.Apps.label(ctx, it.substringAfter(':')) } +
                        ". They're turned back on automatically once protection is on.",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = {
                    Thread {
                        restoreTempRemoved(store)
                        scope.launch { removed = store.tempRemoved; scan() }
                    }.start()
                }) { Text("Turn them back on now") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = ::scan) { Text("Scan again") }
                if (list != null && list.all { pauseGoogle && it.pkg == ShizukuSetup.GMS }) Button(
                    enabled = !busy,
                    onClick = { onRetry(list.filter { it.pkg == ShizukuSetup.GMS }.map { it.userId }.toSet()) },
                ) {
                    if (busy) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
                    Text("Activate protection")
                }
            }
        }
    }
}

@Composable
private fun Step(n: Int, title: String, body: String?, content: (@Composable () -> Unit)?) {
    Row(Modifier.padding(top = 16.dp)) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                Text("$n", style = MaterialTheme.typography.labelLarge)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            body?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            content?.let { Spacer(Modifier.height(8.dp)); it() }
        }
    }
}

/**
 * Apps turned off during setup (hidden accounts, or Google apps paused for activation) that couldn't be
 * turned back on yet, e.g. because Shizuku stopped. Never leave someone's apps silently off.
 */
@Composable
private fun StillOffCard(store: Store, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var off by remember { mutableStateOf(store.tempRemoved + store.paused) }
    LaunchedEffect(Unit) {
        while (true) {
            // Drop apps the user already turned back on in Settings (only checkable for this user).
            val me = android.os.Process.myUid() / 100_000
            fun stillOff(e: String): Boolean {
                val (u, p) = e.split(':', limit = 2)
                if (u.toIntOrNull() != me) return true
                return try {
                    ctx.packageManager.getApplicationEnabledSetting(p) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                } catch (_: Exception) { false } // uninstalled: nothing to turn back on
            }
            store.tempRemoved.filter(::stillOff).toSet().let { if (it != store.tempRemoved) store.tempRemoved = it }
            store.paused.filter(::stillOff).toSet().let { if (it != store.paused) store.paused = it }
            off = store.tempRemoved + store.paused
            delay(3_000)
        }
    }
    if (off.isEmpty()) return
    SectionCard("Apps still turned off", Icons.Filled.Warning, danger = true) {
        Text(
            "These were turned off during setup and aren't back on yet. Start Shizuku and tap Turn back on, " +
                "or open each app's page and tap Enable.",
            style = MaterialTheme.typography.bodyMedium,
        )
        off.sorted().forEach { e ->
            val pkg = e.substringAfter(':')
            ListItem(
                headlineContent = { Text(remember(pkg) { com.yogev.nightlock.ui.Apps.label(ctx, pkg) }) },
                supportingContent = { Text(pkg) },
                trailingContent = {
                    TextButton(onClick = {
                        try {
                            ctx.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
                        } catch (_: Exception) {}
                    }) { Text("Open") }
                },
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            )
        }
        Button(onClick = {
            if (ShizukuSetup.state() != ShizukuSetup.State.READY) { toast("Start Shizuku first"); return@Button }
            Thread {
                restoreTempRemoved(store)
                val ok = ShizukuSetup.restorePaused(store)
                scope.launch {
                    off = store.tempRemoved + store.paused
                    toast(if (off.isEmpty() && ok) "All apps are back on" else "Some apps are still off")
                }
            }.start()
        }) { Text("Turn back on") }
    }
}

// ---------------------------------------------------------------- pending / schedule / home / rules

@Composable
private fun PendingCard(s: Snap, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(Icons.Filled.DateRange, null) },
            supportingContent = { Text("Applies ${Fmt.dayTime(ctx, s.pendingAt)} · in ${Fmt.duration(s.pendingAt - s.now)}") },
            trailingContent = { TextButton(onClick = onCancel) { Text("Cancel") } },
        ) { Text("Change scheduled") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleCard(d: Settings, onChange: (Settings) -> Unit) {
    val ctx = LocalContext.current
    var editing by remember { mutableStateOf<Boolean?>(null) } // true = start, false = end
    SectionCard("Schedule", painter = R.drawable.ic_bedtime) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TimeTile("Bedtime", Fmt.splitMinute(ctx, d.startMin), R.drawable.ic_bedtime, Modifier.weight(1f)) { editing = true }
            TimeTile("Wake up", Fmt.splitMinute(ctx, d.endMin), R.drawable.ic_sunny, Modifier.weight(1f)) { editing = false }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            if (d.startMin == d.endMin) "Bedtime and wake-up can't be the same time"
            else "${Fmt.nightLength(d.startMin, d.endMin)} of locked night, every day",
            style = MaterialTheme.typography.bodyMedium,
            color = if (d.startMin == d.endMin) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    editing?.let { start ->
        val cur = if (start) d.startMin else d.endMin
        val state = rememberTimePickerState(cur / 60, cur % 60, android.text.format.DateFormat.is24HourFormat(ctx))
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (start) "Bedtime" else "Wake up") },
            text = { TimePicker(state) },
            confirmButton = {
                TextButton(onClick = {
                    val m = state.hour * 60 + state.minute
                    onChange(if (start) d.copy(startMin = m) else d.copy(endMin = m)); editing = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun TimeTile(label: String, time: Pair<String, String?>, icon: Int, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick, modifier = modifier, shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(icon), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(4.dp))
            com.yogev.nightlock.ui.BigTime(time, MaterialTheme.typography.displaySmall, MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun PlacesCard(d: Settings, s: Snap, onChange: (Settings) -> Unit, toast: (String) -> Unit) {
    // Index being edited, or -1 for a new place. Saveable: the activity may be recreated while the map is open.
    var editing by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Int?>(null) }
    val picker = rememberLauncherForActivityResult(MapPickerActivity.Contract()) { r ->
        val i = editing; editing = null
        if (r == null || i == null) return@rememberLauncherForActivityResult
        val p = Place(r.name, r.lat, r.lon, r.radiusM)
        if (i < 0) { onChange(d.copy(places = d.places + p)); toast("${p.name} added") }
        else { onChange(d.copy(places = d.places.toMutableList().also { it[i] = p })); toast("${p.name} updated") }
    }
    fun edit(i: Int) {
        editing = i
        val p = d.places.getOrNull(i)
        picker.launch(
            if (p != null) MapPickerActivity.Result(p.lat, p.lon, p.radiusM, p.name)
            else MapPickerActivity.Result(Double.NaN, Double.NaN, 150, if (d.places.isEmpty()) "Home" else "")
        )
    }
    var confirmRemove by remember { mutableStateOf<Int?>(null) }

    SectionCard(if (d.places.size > 1) "Places" else "Home", Icons.Filled.Home) {
        if (d.places.isEmpty()) {
            Surface(
                onClick = { edit(-1) },
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth().height(140.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(Icons.Filled.Place, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(8.dp))
                    Text("Choose your home on the map", style = MaterialTheme.typography.titleSmall)
                    Text("Tap to open the map", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            return@SectionCard
        }
        if (d.places.size > 1) {
            Text("The phone locks at night while it's in any of these.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
        }
        d.places.forEachIndexed { i, p ->
            if (i > 0) Spacer(Modifier.height(16.dp))
            Surface(
                onClick = { edit(i) },
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth().height(if (d.places.size > 1) 140.dp else 180.dp),
            ) {
                com.yogev.nightlock.ui.MapPreview(p.lat, p.lon, p.radiusM, Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.titleSmall)
                    val dist = s.distances[p]
                    Text(
                        "Radius ${Fmt.distance(p.radiusM.toFloat())}" + when {
                            dist == null -> ""
                            dist <= p.radiusM -> " · You're here now"
                            else -> " · You're ${Fmt.distance(dist)} away"
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { edit(i) }) { Icon(Icons.Filled.Edit, "Edit ${p.name}") }
                // At least one place is needed for the lock to ever apply.
                if (d.places.size > 1) IconButton(onClick = { confirmRemove = i }) { Icon(Icons.Filled.Delete, "Remove ${p.name}") }
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = { edit(-1) }) {
            Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Add a place")
        }
    }

    confirmRemove?.let { i ->
        val p = d.places.getOrNull(i) ?: return@let
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove ${p.name}?") },
            text = { Text("The phone won't lock at night there anymore (after the cool-down, once you save).") },
            confirmButton = { TextButton(onClick = {
                onChange(d.copy(places = d.places.filterIndexed { j, _ -> j != i })); confirmRemove = null
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RulesCard(d: Settings, onChange: (Settings) -> Unit) {
    SectionCard("Rules", Icons.Filled.CheckCircle) {
        ListItem(
            checked = d.unlockOnLeave,
            onCheckedChange = { onChange(d.copy(unlockOnLeave = it)) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            supportingContent = { Text("End the lock early if GPS shows you've left. It locks again if you come back before wake-up.") },
            trailingContent = { Switch(d.unlockOnLeave, onCheckedChange = null) },
        ) { Text("Unlock when I leave home") }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        var picking by remember { mutableStateOf(false) }
        ListItem(
            onClick = { picking = true },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            supportingContent = { Text("How long any later change (or removing the app) waits before it applies. Longer means harder to cheat.") },
            trailingContent = {
                Text(Fmt.hours(d.cooldownHours), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary)
            },
        ) { Text("Change cool-down") }
        if (picking) CooldownSheet(d.cooldownHours, onDismiss = { picking = false }) {
            onChange(d.copy(cooldownHours = it))
        }
    }
}

/** Slider stops: every hour up to 12 h, then coarser steps up to a week. */
private val COOLDOWN_STOPS = (0..12).toList() + listOf(15, 18, 21, 24, 30, 36, 42, 48, 60, 72, 96, 120, 144, 168)
private val COOLDOWN_PRESETS = listOf(0, 1, 3, 6, 12, 24, 48, 72, 168)
private const val COOLDOWN_MAX = 168

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CooldownSheet(current: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    var h by remember { mutableIntStateOf(current.coerceIn(0, COOLDOWN_MAX)) }
    fun stopIndex(v: Int) = COOLDOWN_STOPS.indices.minBy { kotlin.math.abs(COOLDOWN_STOPS[it] - v) }
    val slider = rememberSliderState(stopIndex(h).toFloat(), COOLDOWN_STOPS.size - 2, 0f..(COOLDOWN_STOPS.size - 1).toFloat())
    fun set(v: Int) {
        h = v.coerceIn(0, COOLDOWN_MAX)
        slider.value = stopIndex(h).toFloat()
    }

    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberBottomSheetState(
            androidx.compose.material3.SheetValue.Hidden,
            setOf(androidx.compose.material3.SheetValue.Hidden, androidx.compose.material3.SheetValue.Expanded),
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Change cool-down", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                if (h == 0) "Changes and removal apply right away. Easy to cheat at bedtime."
                else "Changes and removal apply ${Fmt.hours(h)} after you make them.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.FilledTonalIconButton(onClick = { set(h - 1) }, enabled = h > 0) {
                    Text("−", style = MaterialTheme.typography.titleLarge)
                }
                Text(
                    Fmt.hours(h), style = MaterialTheme.typography.displaySmall,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.FilledTonalIconButton(onClick = { set(h + 1) }, enabled = h < COOLDOWN_MAX) {
                    Text("+", style = MaterialTheme.typography.titleLarge)
                }
            }
            Spacer(Modifier.height(8.dp))
            Slider(state = slider, onValueChange = {
                slider.value = it; h = COOLDOWN_STOPS[it.toInt().coerceIn(0, COOLDOWN_STOPS.size - 1)]
            })
            Spacer(Modifier.height(8.dp))
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                COOLDOWN_PRESETS.forEach { v ->
                    androidx.compose.material3.FilterChip(
                        selected = h == v, onClick = { set(v) },
                        label = { Text(Fmt.hours(v)) },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Button(onClick = { onPick(h); onDismiss() }) { Text("Done") }
            }
        }
    }
}

// ---------------------------------------------------------------- removal

@Composable
private fun RemoveCard(s: Snap, store: Store, reload: () -> Unit, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val cd = s.active.cooldownHours
    SectionCard("Remove NightLock", Icons.Filled.Delete, danger = true) {
        when {
            s.deactivateAt == 0L -> {
                Text(
                    if (cd == 0) "Removes all protection so the app can be uninstalled."
                    else "Request removal. After the ${Fmt.hours(cd)} cool-down you'll be able to remove protection and uninstall.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = {
                    store.deactivateAt = System.currentTimeMillis() + cd * 3_600_000L; reload()
                    if (cd > 0) toast("Removal available ${Fmt.dayTime(ctx, store.deactivateAt)}")
                }) { Text(if (cd == 0) "Enable removal" else "Request removal") }
            }
            s.now < s.deactivateAt -> {
                Text("Removal available ${Fmt.dayTime(ctx, s.deactivateAt)} · in ${Fmt.duration(s.deactivateAt - s.now)}",
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = { store.deactivateAt = 0; reload() }) {
                    Icon(Icons.Filled.Close, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Cancel request")
                }
            }
            else -> {
                Text("Cool-down is over. You can now remove protection.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { confirm = true },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError),
                    ) { Text("Remove now") }
                    TextButton(onClick = { store.deactivateAt = 0; reload() }) { Text("Keep NightLock") }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        icon = { Icon(Icons.Filled.Warning, null) },
        title = { Text("Remove protection?") },
        text = { Text("NightLock will stop locking your phone and can then be uninstalled normally.") },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                if (Enforcer.isLocked(ctx)) return@TextButton
                if (Policy.isOwner(ctx)) Policy.removeEverything(ctx)
                else {
                    try { Policy.dpm(ctx).removeActiveAdmin(Policy.admin(ctx)) } catch (_: Exception) {}
                    GuardService.instance?.disableSelf()
                }
                store.configured = false; store.deactivateAt = 0
                ctx.stopService(Intent(ctx, EnforcerService::class.java))
                reload(); toast("Protection removed. You can now uninstall NightLock, switch modes, or add a work profile.")
                if (Protection.autoTimeOff(ctx)) {
                    Toast.makeText(ctx, "Android turned automatic date & time off. Turn it back on here.", Toast.LENGTH_LONG).show()
                    try { ctx.startActivity(Intent(AndroidSettings.ACTION_DATE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                }
            }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------- shared

@Composable
private fun SectionCard(
    title: String,
    icon: ImageVector? = null,
    painter: Int? = null,
    danger: Boolean = false,
    content: @Composable () -> Unit,
) {
    ElevatedCard(colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                when {
                    icon != null -> Icon(icon, null, tint = tint)
                    painter != null -> Icon(painterResource(painter), null, tint = tint)
                }
                Spacer(Modifier.width(12.dp))
                Text(title, style = MaterialTheme.typography.titleMedium,
                    color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}
