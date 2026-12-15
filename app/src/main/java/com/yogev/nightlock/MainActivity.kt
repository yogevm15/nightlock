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
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.yogev.nightlock.ui.Fmt
import com.yogev.nightlock.ui.LocationFetcher
import com.yogev.nightlock.ui.NightLockTheme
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
    val distance: Float?,
    val atHome: Boolean,
)

private fun snap(ctx: android.content.Context): Snap {
    val st = Store(ctx); val now = System.currentTimeMillis(); val s = st.settings
    val dist = if (s.hasHome && st.lastFixTime > 0) FloatArray(1).also {
        Location.distanceBetween(st.lastFixLat, st.lastFixLon, s.homeLat, s.homeLon, it)
    }[0] else null
    return Snap(
        now, Policy.isOwner(ctx), st.configured, s, st.pending, st.pendingApplyAt, st.deactivateAt,
        st.lastFixTime, dist, Enforcer.atHome(st, s, now),
    )
}

private val COOLDOWNS = listOf(0, 12, 24, 48, 72)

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
    fun doSave() {
        val now = System.currentTimeMillis()
        val cd = store.settings.cooldownHours
        if (!store.configured || cd == 0) {
            store.settings = draft; store.configured = true; store.pending = null; store.pendingApplyAt = 0
            toast("Saved. Your schedule is active.")
        } else {
            store.pending = draft; store.pendingApplyAt = now + cd * 3_600_000L
            toast("Change scheduled for ${Fmt.dayTime(ctx, store.pendingApplyAt)}")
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
                        Text(
                            if (!s.configured || cd == 0) "Applies right away" else "Applies in $cd h",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (s.configured) TextButton(onClick = { draft = baseline }) { Text("Discard") }
                        Button(onClick = { if (!s.configured || cd == 0) doSave() else confirmSave = true }) {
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
            if (!s.owner) SetupCard(onDone = { reload(); toast("Protection is on") })
            if (s.pending != null) PendingCard(s) {
                store.pending = null; store.pendingApplyAt = 0; reload(); toast("Scheduled change cancelled")
            }
            ScheduleCard(draft) { draft = it }
            HomeCard(draft, s, onChange = { draft = it }, toast = { toast(it) })
            RulesCard(draft) { draft = it }
            if (s.owner && s.configured) RemoveCard(s, store, reload = ::reload, toast = { toast(it) })
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmSave) AlertDialog(
        onDismissRequest = { confirmSave = false },
        icon = { Icon(Icons.Filled.DateRange, null) },
        title = { Text("Schedule this change?") },
        text = {
            Text(
                "To stop late-night bargaining, changes take effect after the ${s.active.cooldownHours} h cool-down " +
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
        !s.owner -> St(Icons.Filled.Warning, false, "Protection is off",
            "Finish setup below. Until then NightLock can be bypassed.", cs.errorContainer, cs.onErrorContainer)
        !s.configured || !a.hasHome -> St(Icons.Filled.Info, false, "Almost there",
            "Pick your bedtime and set your home location, then tap Activate.", cs.secondaryContainer, cs.onSecondaryContainer)
        inWindow -> St(null, true, "Bedtime now",
            if (s.atHome) "Locking…" else "The phone locks as soon as you get home.", cs.tertiaryContainer, cs.onTertiaryContainer)
        else -> {
            val next = Schedule.nextAt(s.now, a.startMin)
            St(null, true, "Locks tonight at ${Fmt.minute(ctx, a.startMin)}",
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
            if (s.configured && a.hasHome) {
                Spacer(Modifier.height(12.dp))
                val loc = when {
                    s.fixTime == 0L -> "Waiting for GPS…"
                    s.atHome -> "At home" + (s.distance?.let { " · ${Fmt.distance(it)} from center" } ?: "")
                    s.distance != null -> "Away · ${Fmt.distance(s.distance)} from home"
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
private fun SetupCard(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    var method by remember { mutableIntStateOf(0) }
    var shizuku by remember { mutableStateOf(ShizukuSetup.state()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val cmd = "adb shell dpm set-device-owner ${ctx.packageName}/.AdminReceiver"

    fun activate() {
        busy = true; error = null
        Thread {
            val (code, out) = try { ShizukuSetup.setDeviceOwner(ctx) } catch (e: Exception) { -1 to e.toString() }
            scope.launch {
                busy = false
                if (Policy.isOwner(ctx)) { Policy.applyBaseline(ctx); EnforcerService.start(ctx); onDone() }
                else error = (if (out.contains("account", true))
                    "There's still an account on the phone. Remove all of them (step 1) and try again.\n\n" else "") +
                    "dpm exit $code: ${out.ifBlank { "no output" }}"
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

    SectionCard("Set up protection", Icons.Filled.Lock) {
        Text(
            "NightLock needs to become the phone's device owner. That's what stops it from being " +
                "uninstalled or bypassed. You only do this once.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        Step(3, "Add your accounts back", "Do this after protection shows as on.", content = null)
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
private fun HomeCard(d: Settings, s: Snap, onChange: (Settings) -> Unit, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    val fetcher = remember { LocationFetcher(ctx) }
    DisposableEffect(Unit) { onDispose { fetcher.cancel() } }
    var fetching by remember { mutableStateOf(false) }
    var accuracy by remember { mutableStateOf<Float?>(null) }
    var editCoords by remember { mutableStateOf(false) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun locate() {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION); return
        }
        fetching = true; accuracy = null
        fetcher.fetch(onProgress = { accuracy = it.accuracy }) { loc ->
            fetching = false
            if (loc == null) toast("Couldn't get a GPS fix. Try near a window.")
            else {
                onChange(d.copy(homeLat = loc.latitude, homeLon = loc.longitude))
                toast("Home set (±${loc.accuracy.toInt()} m)")
            }
        }
    }

    SectionCard("Home", Icons.Filled.Home) {
        if (d.hasHome) {
            ListItem(
                onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${d.homeLat},${d.homeLon}?q=${d.homeLat},${d.homeLon}(Home)")))
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                leadingContent = { Icon(Icons.Filled.Place, null, tint = MaterialTheme.colorScheme.primary) },
                supportingContent = { Text("Tap to view on map") },
                trailingContent = { IconButton(onClick = { editCoords = true }) { Icon(Icons.Filled.Edit, "Edit coordinates") } },
            ) { Text("%.5f, %.5f".format(java.util.Locale.US, d.homeLat, d.homeLon)) }
        } else {
            Text("Stand at home and set your location.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = ::locate, enabled = !fetching) {
                if (fetching) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(accuracy?.let { "Locating · ±${it.toInt()} m" } ?: "Locating…")
                } else {
                    Icon(Icons.Filled.LocationOn, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (d.hasHome) "Use current location" else "Set to current location")
                }
            }
            if (!d.hasHome) TextButton(onClick = { editCoords = true }) { Text("Enter manually") }
        }
        HorizontalDivider(Modifier.padding(vertical = 16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Home radius", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(Fmt.distance(d.radiusM.toFloat()), style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary)
        }
        val radius = rememberSliderState(d.radiusM.toFloat(), 37, 50f..1000f)
        LaunchedEffect(d.radiusM) { if (radius.value.toInt() != d.radiusM) radius.value = d.radiusM.toFloat() }
        Slider(
            state = radius,
            onValueChange = { radius.value = it; onChange(d.copy(radiusM = (it / 25).toInt() * 25)) },
        )
        Text(
            "How close to home counts as \"home\". 100–200 m works for most homes. Make it bigger if GPS is poor indoors.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (editCoords) {
        var lat by remember { mutableStateOf(if (d.hasHome) d.homeLat.toString() else "") }
        var lon by remember { mutableStateOf(if (d.hasHome) d.homeLon.toString() else "") }
        val la = lat.replace(',', '.').toDoubleOrNull(); val lo = lon.replace(',', '.').toDoubleOrNull()
        val valid = la != null && lo != null && la in -90.0..90.0 && lo in -180.0..180.0
        AlertDialog(
            onDismissRequest = { editCoords = false },
            title = { Text("Home coordinates") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val kb = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    OutlinedTextField(lat, { lat = it }, label = { Text("Latitude") }, singleLine = true, keyboardOptions = kb)
                    OutlinedTextField(lon, { lon = it }, label = { Text("Longitude") }, singleLine = true, keyboardOptions = kb)
                }
            },
            confirmButton = {
                TextButton(enabled = valid, onClick = { onChange(d.copy(homeLat = la!!, homeLon = lo!!)); editCoords = false }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { editCoords = false }) { Text("Cancel") } },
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
        Text("Change cool-down", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        Text(
            "How long any later change (or removing the app) takes to apply. Longer means harder to cheat.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            COOLDOWNS.forEachIndexed { i, h ->
                SegmentedButton(
                    selected = d.cooldownHours == h,
                    onClick = { onChange(d.copy(cooldownHours = h)) },
                    shape = SegmentedButtonDefaults.itemShape(i, COOLDOWNS.size),
                    icon = {},
                ) { Text(if (h == 0) "Off" else "${h}h") }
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
                    else "Request removal. After the $cd h cool-down you'll be able to remove protection and uninstall.",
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
                Policy.removeEverything(ctx)
                store.configured = false; store.deactivateAt = 0
                ctx.stopService(Intent(ctx, EnforcerService::class.java))
                reload(); toast("Protection removed. You can uninstall NightLock now.")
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
