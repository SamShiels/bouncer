package com.sam.bouncer.ui.feeds

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.data.AppSettings
import com.sam.bouncer.data.BouncerDatabase
import com.sam.bouncer.data.SpamEntry
import com.sam.bouncer.data.SyncWorker
import com.sam.bouncer.ui.DottedLeader
import com.sam.bouncer.ui.MonoText
import com.sam.bouncer.ui.community.CommunityInfo
import com.sam.bouncer.ui.PaperCard
import com.sam.bouncer.ui.SectionHeader
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** One row on the Sources page (built-in lists and user feeds alike). */
private data class FeedRow(
    val id: String,
    val name: String,
    val subtitle: String,
    val url: String?,
    val count: Int,
    val version: String?,
    val error: String?,
    val enabled: Boolean,
    val removable: Boolean,
)

private suspend fun loadFeedRows(app: BouncerApp): List<FeedRow> {
    val s = app.settings.current
    val rows = mutableListOf<FeedRow>()
    rows += FeedRow(
        id = SpamEntry.ORIGIN_CALLSHIELD,
        name = "CallShield community DB",
        subtitle = "Built-in · 51k+ numbers, US-centric · syncs live",
        url = null,
        count = app.db.spamDao().countByOrigin(SpamEntry.ORIGIN_CALLSHIELD),
        version = app.metaString(BouncerDatabase.sourceVersionKey(SpamEntry.ORIGIN_CALLSHIELD)),
        error = app.metaString(BouncerDatabase.sourceErrorKey(SpamEntry.ORIGIN_CALLSHIELD)),
        enabled = s.callShieldEnabled,
        removable = false,
    )
    rows += FeedRow(
        id = SpamEntry.ORIGIN_COMMUNITY,
        name = "Bouncer community reports",
        subtitle = buildString {
            append("Signed snapshot · community report counts · ")
            when (s.communityAction) {
                AppSettings.COMMUNITY_ACTION_BLOCK_ALL ->
                    append(if (s.communityEnabled) "blocks reported numbers" else "off")
                AppSettings.COMMUNITY_ACTION_BLOCK_ABOVE ->
                    append(if (s.communityEnabled) "blocks above ${s.communityBlockThreshold} reports" else "off")
                else ->
                    append(if (s.communityEnabled) "warns during the call — never blocks" else "off — calls ring as usual")
            }
        },
        url = s.communityUrl.ifBlank { null },
        count = app.db.spamDao().countByOrigin(SpamEntry.ORIGIN_COMMUNITY),
        version = app.metaString(BouncerDatabase.sourceVersionKey(SpamEntry.ORIGIN_COMMUNITY)),
        error = app.metaString(BouncerDatabase.sourceErrorKey(SpamEntry.ORIGIN_COMMUNITY)),
        enabled = s.communityEnabled,
        removable = false,
    )
    for (f in s.feeds) {
        rows += FeedRow(
            id = f.id,
            name = f.name,
            subtitle = "Your feed · syncs from a URL",
            url = f.url,
            count = app.db.spamDao().countByOrigin(f.id),
            version = app.metaString(BouncerDatabase.sourceVersionKey(f.id)),
            error = app.metaString(BouncerDatabase.sourceErrorKey(f.id)),
            enabled = f.enabled,
            removable = true,
        )
    }
    return rows
}

/**
 * Sources: all the lists the book is printed from — CallShield, the
 * community snapshot, and any user-added URL feeds. Toggling a list off
 * stops it blocking immediately but keeps its numbers stored (re-enabling
 * is instant and works offline); removing a feed deletes its numbers.
 * The community row is the exception to "lists block calls": by default
 * it only warns during the call and labels it — it never blocks; letting
 * it block is a Colophon setting.
 */
@Composable
fun FeedsScreen(app: BouncerApp) {
    val scope = rememberCoroutineScope()
    val settings by app.settings.state.collectAsState()
    var rows by remember { mutableStateOf<List<FeedRow>?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var syncing by remember { mutableStateOf(false) }
    var addOpen by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf<FeedRow?>(null) }

    LaunchedEffect(tick) { rows = loadFeedRows(app) }
    LaunchedEffect(settings) { rows = loadFeedRows(app) }
    LaunchedEffect(Unit) {
        // WorkManager initialization can throw on OEM ROMs and this
        // composition is not the place to find out: a failure just leaves
        // the "syncing" indicator off, and the effect retries when the
        // screen is re-entered.
        try {
            val wm = WorkManager.getInstance(app)
            wm.getWorkInfosForUniqueWorkFlow(SyncWorker.WORK_NOW)
                .map { it.firstOrNull() }
                .collect { info ->
                    val wasRunning = syncing
                    syncing = info?.state == WorkInfo.State.RUNNING
                    if (wasRunning && !syncing) tick++
                }
        } catch (e: Exception) {
            Log.w("Feeds", "sync state unavailable: ${e.message}")
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeader("Sources")
                    Text(
                        "Lists that block calls. Switching a list off keeps its numbers stored, " +
                            "so switching it back on works instantly, offline. Removing a feed " +
                            "deletes its numbers. The community row is different: it only labels " +
                            "calls as suspected spam — it never blocks one.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = { app.syncNow(); tick++ },
                        enabled = !syncing,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (syncing) "Checking…" else "Sync now") }
                }
            }
        }

        (rows ?: emptyList()).forEach { row ->
            item {
                PaperCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(row.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                row.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (row.url != null) {
                                MonoText(
                                    row.url,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            DottedLeader(
                                label = "Entries on file",
                                value = "${row.count}" +
                                    (if (row.version != null) " · v${row.version}" else "") +
                                    (if (!row.enabled) " · off" else ""),
                            )
                            if (row.error != null) {
                                Text(
                                    "Last sync failed: ${row.error}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        Switch(checked = row.enabled, onCheckedChange = { v ->
                            scope.launch {
                                when (row.id) {
                                    SpamEntry.ORIGIN_CALLSHIELD -> app.feeds.setCallShieldEnabled(v)
                                    SpamEntry.ORIGIN_COMMUNITY -> app.feeds.setCommunityEnabled(v)
                                    else -> app.feeds.setFeedEnabled(row.id, v)
                                }
                                tick++
                            }
                        })
                        if (row.removable) {
                            IconButton(onClick = { confirmRemove = row }) {
                                Icon(Icons.Filled.Delete, contentDescription = "Remove ${row.name}")
                            }
                        }
                    }
                }
            }
            if (row.id == SpamEntry.ORIGIN_COMMUNITY) {
                // The explainer lives right under the row so the toggle and
                // the story of what the toggle does are on the same card stack.
                item {
                    PaperCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader("How the community list works")
                            CommunityInfo()
                        }
                    }
                }
            }
        }

        item {
            OutlinedButton(
                onClick = { addOpen = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.height(4.dp))
                Text("Add a source")
            }
        }

        item { Spacer(Modifier.height(8.dp)) }
    }

    if (addOpen) {
        AddFeedDialog(app = app, onDismiss = { addOpen = false }, onAdded = { tick++ })
    }
    confirmRemove?.let { row ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove source?", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Text(
                    "Remove “${row.name}”? This deletes the feed and its ${row.count} numbers. " +
                        "You can add it again later.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = null
                    scope.launch {
                        app.feeds.removeFeed(row.id)
                        tick++
                    }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AddFeedDialog(app: BouncerApp, onDismiss: () -> Unit, onAdded: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val valid = name.isNotBlank() && Regex("^https?://\\S+$").matches(url.trim())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a source", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; error = null },
                    label = { Text("URL (https://…)") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    isError = error != null,
                    supportingText = error?.let { e -> { Text(e) } },
                )
                Text(
                    "Any URL serving a text list (one number per line) or a JSON array of numbers. " +
                        "List numbers as +27… for best coverage.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    scope.launch {
                        val err = app.feeds.addFeed(name, url)
                        if (err == null) {
                            onDismiss()
                            onAdded()
                        } else {
                            error = err
                        }
                    }
                },
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
