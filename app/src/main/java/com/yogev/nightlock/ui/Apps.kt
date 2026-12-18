package com.yogev.nightlock.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.yogev.nightlock.Policy
import com.yogev.nightlock.R
import com.yogev.nightlock.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A launchable app. [id] is what we store: a package name, or [Settings.DIALER]. */
data class AppEntry(val id: String, val pkg: String?, val label: String, val note: String? = null)

object Apps {
    fun resolve(ctx: Context, id: String): AppEntry {
        if (id == Settings.DIALER) {
            val pkg = Policy.dialerPackage(ctx)
            return AppEntry(id, pkg, pkg?.let { label(ctx, it) } ?: "Phone", "Your default phone app")
        }
        return AppEntry(id, id, label(ctx, id))
    }

    fun label(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    fun icon(ctx: Context, pkg: String?, sizePx: Int): ImageBitmap? = try {
        pkg?.let { ctx.packageManager.getApplicationIcon(it).toBitmap(sizePx, sizePx).asImageBitmap() }
    } catch (_: Exception) { null }

    /** All apps with a launcher icon, except NightLock itself, sorted by name. */
    fun launchable(ctx: Context): List<AppEntry> {
        val pm = ctx.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.distinct()
            .filter { it != ctx.packageName }
            .map { AppEntry(it, it, label(ctx, it)) }
            .sortedBy { it.label.lowercase() }
    }
}

@Composable
fun AppIcon(pkg: String?, size: androidx.compose.ui.unit.Dp = 40.dp) {
    val ctx = LocalContext.current
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    val bmp by produceState<ImageBitmap?>(null, pkg) { value = withContext(Dispatchers.IO) { Apps.icon(ctx, pkg, px) } }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it, null, Modifier.size(size)) }
            ?: Surface(Modifier.size(size), shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHighest) {}
    }
}

/**
 * "Apps during the lock" card: either an allow list (only these work) or a block list (only these are blocked).
 * Stricter edits (removing an allowed app, adding a blocked one) apply on save; looser ones wait for the cool-down.
 */
@Composable
fun AppsCard(
    draft: Settings,
    active: Settings,
    pending: Settings?,
    pendingAt: Long,
    cooldownApplies: Boolean,
    unsuspendable: Set<String> = emptySet(),
    onChange: (Settings) -> Unit,
) {
    val ctx = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    val block = draft.blockMode
    val ids = if (block) draft.blockedApps else draft.allowedApps
    val entries = remember(ids) {
        ids.map { Apps.resolve(ctx, it) }.sortedWith(compareBy({ it.id != Settings.DIALER }, { it.label.lowercase() }))
    }
    // Block list: apps you removed that stay blocked until the cool-down passes.
    val stillBlocked = remember(block, active.blockedApps, draft.blockedApps) {
        if (!block || !active.blockMode) emptyList()
        else (active.blockedApps - draft.blockedApps).map { Apps.resolve(ctx, it) }.sortedBy { it.label.lowercase() }
    }
    val dialer = remember { Policy.dialerPackage(ctx) }
    val callPkgs = remember { Policy.callPackages(ctx).toSet() }
    val alarmPkgs = remember { Policy.alarmPackages(ctx).toSet() - callPkgs }
    fun has(set: Set<String>) = Settings.DIALER in set || (dialer != null && dialer in set)
    // Calls always work; without the phone app on the lock screen you can still answer and make emergency calls.
    val phoneHidden = !block && !has(draft.allowedApps)
    fun later(t: String) = if (cooldownApplies) "$t after the cool-down once saved" else null

    ElevatedCard(colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_apps), null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text("Apps during the lock", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(12.dp))
            androidx.compose.material3.SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(false to "Allow only these", true to "Block these").forEachIndexed { i, (mode, label) ->
                    SegmentedButton(
                        selected = block == mode, onClick = { onChange(draft.copy(blockMode = mode)) },
                        shape = SegmentedButtonDefaults.itemShape(i, 2),
                    ) { Text(label) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (block) "Only these apps are blocked at night. Everything else works normally. " +
                    "Adding an app applies right away; " + (if (cooldownApplies) "removing one waits for the cool-down." else "removing one applies right away.")
                else "Everything is locked except these apps, which show up on the lock screen. " +
                    "Removing an app applies right away; " + (if (cooldownApplies) "adding one waits for the cool-down." else "adding one applies right away."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (block != active.blockMode && cooldownApplies) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (pending?.blockMode == block) "Switching modes applies ${Fmt.dayTime(ctx, pendingAt)}."
                    else "Switching modes waits for the cool-down once saved.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (entries.isEmpty()) {
                Text(
                    if (block) "No blocked apps yet. Nothing is blocked at night." else "No apps. The lock screen is all you get.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 12.dp),
                )
            }
            entries.forEach { e ->
                val activeSet = if (block) active.blockedApps else active.allowedApps
                val pendingSet = pending?.let { if (block) it.blockedApps else it.allowedApps }
                val status = when {
                    block && (e.id == Settings.DIALER || e.pkg in callPkgs) -> "Not blocked: calls always work"
                    block && e.pkg in alarmPkgs -> "Not blocked: alarms always work"
                    block && e.pkg != null && e.pkg in unsuspendable ->
                        "Android doesn't allow blocking this app in Maximum mode"
                    e.id in activeSet && block == active.blockMode -> e.note
                    block -> "Blocked as soon as you save"
                    pendingSet != null && e.id in pendingSet && cooldownApplies -> "Added · works from ${Fmt.dayTime(ctx, pendingAt)}"
                    else -> later("New · works") ?: e.note
                }
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { AppIcon(e.pkg) },
                    supportingContent = status?.let { { Text(it) } },
                    trailingContent = {
                        IconButton(onClick = {
                            onChange(if (block) draft.copy(blockedApps = draft.blockedApps - e.id)
                                     else draft.copy(allowedApps = draft.allowedApps - e.id))
                        }) { Icon(Icons.Filled.Close, "Remove ${e.label}") }
                    },
                ) { Text(e.label) }
            }
            stillBlocked.forEach { e ->
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { AppIcon(e.pkg) },
                    supportingContent = {
                        Text(if (pending != null && e.id !in pending.blockedApps) "Still blocked · unblocks ${Fmt.dayTime(ctx, pendingAt)}"
                             else "Still blocked · unblocks after the cool-down once saved")
                    },
                    trailingContent = {
                        androidx.compose.material3.TextButton(onClick = {
                            onChange(draft.copy(blockedApps = draft.blockedApps + e.id))
                        }) { Text("Keep") }
                    },
                ) { Text(e.label, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (phoneHidden) "Calls always work: you can still answer calls and make emergency calls, " +
                    "the phone app just isn't on the lock screen."
                else "Calls always work during a lock, whatever you choose here.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { adding = true }) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                Text(if (block) "Block an app" else "Allow an app")
            }
        }
    }

    if (adding) AppPickerSheet(
        title = if (block) "Block an app" else "Allow an app",
        // The phone app can't be blocked (calls always work).
        exclude = ids + listOfNotNull(dialer.takeIf { Settings.DIALER in ids }) + (if (block) callPkgs + alarmPkgs + Settings.DIALER else emptySet()),
        onDismiss = { adding = false },
    ) { id ->
        onChange(if (block) draft.copy(blockedApps = draft.blockedApps + id) else draft.copy(allowedApps = draft.allowedApps + id))
        adding = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppPickerSheet(title: String, exclude: Set<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    val all by produceState<List<AppEntry>?>(null) { value = withContext(Dispatchers.IO) { Apps.launchable(ctx) } }
    val dialer = remember { Policy.dialerPackage(ctx) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp))
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth(),
                placeholder = { Text("Search apps") }, singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                shape = MaterialTheme.shapes.extraLarge,
            )
            Spacer(Modifier.height(8.dp))
            val list = all
            if (list == null) {
                Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                val shown = list.filter { it.id !in exclude && (query.isBlank() || it.label.contains(query.trim(), true)) }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp)) {
                    items(shown, key = { it.id }) { e ->
                        ListItem(
                            onClick = { onPick(if (e.pkg == dialer) Settings.DIALER else e.id) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = { AppIcon(e.pkg) },
                        ) { Text(e.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    if (shown.isEmpty()) item {
                        Text("No apps found", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Launches an excluded app from the lock screen. */
fun launchApp(ctx: Context, pkg: String) {
    try {
        ctx.packageManager.getLaunchIntentForPackage(pkg)?.let {
            ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    } catch (_: Exception) {}
}
