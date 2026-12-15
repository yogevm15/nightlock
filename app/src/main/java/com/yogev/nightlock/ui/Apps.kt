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
 * "Allowed during lock" card. Removing an app is immediate on save; adding one waits for the cool-down.
 */
@Composable
fun AppsCard(
    draft: Settings,
    active: Settings,
    pending: Settings?,
    pendingAt: Long,
    cooldownApplies: Boolean,
    onChange: (Settings) -> Unit,
) {
    val ctx = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    val entries = remember(draft.allowedApps) {
        draft.allowedApps.map { Apps.resolve(ctx, it) }
            .sortedWith(compareBy({ it.id != Settings.DIALER }, { it.label.lowercase() }))
    }
    val dialerOff = Settings.DIALER !in draft.allowedApps &&
        Policy.dialerPackage(ctx).let { it == null || it !in draft.allowedApps }

    ElevatedCard(colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_apps), null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text("Excluded apps", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "These apps still work during a lock. They show up on the lock screen. Removing an app applies right away. " +
                    if (cooldownApplies) "Adding one waits for the cool-down." else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            if (entries.isEmpty()) {
                Text("No apps. The lock screen is all you get.", style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp))
            }
            entries.forEach { e ->
                val status = when {
                    e.id in active.allowedApps -> e.note
                    pending != null && e.id in pending.allowedApps && cooldownApplies ->
                        "Added · works from ${Fmt.dayTime(ctx, pendingAt)}"
                    cooldownApplies -> "New · works after the cool-down once saved"
                    else -> e.note
                }
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { AppIcon(e.pkg) },
                    supportingContent = status?.let { { Text(it) } },
                    trailingContent = {
                        IconButton(onClick = { onChange(draft.copy(allowedApps = draft.allowedApps - e.id)) }) {
                            Icon(Icons.Filled.Close, "Remove ${e.label}")
                        }
                    },
                ) { Text(e.label) }
            }
            if (dialerOff) {
                Spacer(Modifier.height(8.dp))
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.errorContainer) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Without the phone app you can't make calls (even emergency calls) or answer them during a lock.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { adding = true }) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Add app")
            }
        }
    }

    if (adding) AppPickerSheet(
        exclude = draft.allowedApps + listOfNotNull(
            Policy.dialerPackage(ctx).takeIf { Settings.DIALER in draft.allowedApps }),
        onDismiss = { adding = false },
    ) { id -> onChange(draft.copy(allowedApps = draft.allowedApps + id)); adding = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppPickerSheet(exclude: Set<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    val all by produceState<List<AppEntry>?>(null) { value = withContext(Dispatchers.IO) { Apps.launchable(ctx) } }
    val dialer = remember { Policy.dialerPackage(ctx) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text("Add an excluded app", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp))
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
