package com.sam.phoneshield.ui.home

import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.sam.phoneshield.PhoneShieldApp
import com.sam.phoneshield.data.BlockedCall
import com.sam.phoneshield.data.NumberNormalizer
import com.sam.phoneshield.data.PhoneShieldDatabase
import com.sam.phoneshield.data.SyncWorker
import com.sam.phoneshield.ui.AddNumberDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.map

private data class SourceRow(val id: String, val name: String, val version: String?, val count: Int)

private data class HomeData(val sources: List<SourceRow>, val lastSync: Long?, val recent: List<BlockedCall>)

private suspend fun loadHomeData(app: PhoneShieldApp): HomeData {
    val rows = app.activeSources().map { s ->
        SourceRow(
            id = s.id,
            name = s.displayName,
            version = app.metaString(PhoneShieldDatabase.sourceVersionKey(s.id)),
            count = app.db.spamDao().countByOrigin(s.id),
        )
    }
    val last = app.metaString(PhoneShieldDatabase.META_LAST_SYNC)?.toLongOrNull()
    val recent = app.db.blockedCallDao().recent(3)
    return HomeData(rows, last, recent)
}

private val timeFmt = SimpleDateFormat("dd MMM yyyy HH:mm", Locale.getDefault())

@Composable
fun HomeScreen(app: PhoneShieldApp, launcher: ActivityResultLauncher<Intent>) {
    val settings by app.settings.state.collectAsState()
    val roles = app.roles
    val screening by roles.screeningHeld
    val redirection by roles.redirectionHeld
    val screeningAvailable by roles.screeningAvailable

    var data by remember { mutableStateOf<HomeData?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var addOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { data = loadHomeData(app) }
    LaunchedEffect(Unit) {
        val wm = WorkManager.getInstance(app)
        wm.getWorkInfosForUniqueWorkFlow(SyncWorker.WORK_NOW)
            .map { it.firstOrNull() }
            .collect { info ->
                syncing = info?.state == WorkInfo.State.RUNNING
            }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Protection", style = MaterialTheme.typography.titleMedium)
                    val status = when {
                        screening -> "Active — calls are screened and blocked or silenced"
                        redirection && settings.silentForward ->
                            "Active — blocked calls go straight to your voicemail"
                        redirection -> "Role granted — turn on 'Silent forward' in Settings"
                        else -> "Not active"
                    }
                    Text(status, style = MaterialTheme.typography.bodyMedium)
                    if (!screening) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (screeningAvailable) {
                                TextButton(
                                    onClick = {
                                        val intent = roles.requestScreening()
                                        if (intent != null) launcher.launch(intent)
                                    },
                                ) { Text("Enable call screening") }
                            }
                            if (!redirection) {
                                TextButton(onClick = { launcher.launch(roles.requestRedirection()) }) {
                                    Text("Enable call redirection")
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Spam database", style = MaterialTheme.typography.titleMedium)
                    val d = data
                    if (d == null) {
                        Text("Loading…", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        d.sources.forEach { s ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(s.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${if (s.version != null) "v${s.version} · " else ""}${s.count} numbers",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        if (d.lastSync != null) {
                            Text(
                                "Last updated ${timeFmt.format(Date(d.lastSync))}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(
                            enabled = !syncing,
                            onClick = { app.syncNow() },
                        ) { Text(if (syncing) "Checking…" else "Check for updates") }
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text("Personal block list", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Numbers you block yourself. They beat everything — even the database.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Button(onClick = { addOpen = true }) { Text("Add number") }
                }
            }
        }

        item {
            val recent = data?.recent.orEmpty()
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Recently blocked", style = MaterialTheme.typography.titleMedium)
                    if (recent.isEmpty()) {
                        Text("Nothing blocked yet.", style = MaterialTheme.typography.bodySmall)
                    }
                    recent.forEach { c ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(NumberNormalizer.display(c.number, Locale.getDefault().country))
                            Text(c.reason, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(8.dp)) }
    }

    if (addOpen) {
        AddNumberDialog(app = app) { addOpen = false }
    }
}
