package com.sam.bouncer.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.data.CallLog
import com.sam.bouncer.data.NumberNormalizer
import com.sam.bouncer.ui.DotLeader
import com.sam.bouncer.ui.MonoText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

private val timeFmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())

/**
 * The Ledger: every call the phone received, most recent first, ruled
 * like a book of accounts — blocked and silenced calls with their reason,
 * rang calls plainly, and outbound calls forwarded to voicemail tagged
 * "Redirected".
 * Per row:
 *  - blocked rows: "Permit 24 h" (temporary allow, false-positive fix) and
 *    "Block" (opens the Directory with this number prefilled; confirming
 *    there moves it into the permanent personal block list)
 *  - rang rows: "Block" only — permitting a number that already rang is a
 *    no-op
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockedLogScreen(app: BouncerApp, onBlock: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf<List<CallLog>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(tick) {
        log = app.db.callLogDao().recent(50)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ledger", style = MaterialTheme.typography.headlineSmall) },
                actions = {
                    if (log.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    app.db.callLogDao().clear()
                                    tick++
                                }
                            },
                        ) { Text("Clear") }
                    }
                },
            )
        },
    ) { padding ->
        if (log.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("The ledger is clean.", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(
                    "No calls logged yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(log.size) { i ->
                    val c = log[i]
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            MonoText(
                                timeFmt.format(Date(c.ts)),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            DotLeader(Modifier.weight(1f).height(6.dp).padding(horizontal = 8.dp))
                            MonoText(
                                NumberNormalizer.displayExpanded(c.number, app.deviceCountry()),
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val label = when {
                                c.direction == "out" -> "Redirected to voicemail"
                                !c.blocked -> c.reason.ifBlank { "Rang" }
                                else -> c.reason
                            }
                            Text(
                                label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (c.blocked) {
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            app.store.tempAllow(c.number, 24 * 3600 * 1000L, app.deviceCountry())
                                            tick++
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.Filled.PersonAdd,
                                        contentDescription = "Permit ${c.number} for 24 hours",
                                    )
                                }
                            }
                            IconButton(
                                enabled = NumberNormalizer.clean(c.number).isNotEmpty(),
                                onClick = {
                                    onBlock(NumberNormalizer.displayExpanded(c.number, app.deviceCountry()))
                                },
                            ) {
                                Icon(
                                    Icons.Filled.Block,
                                    contentDescription = "Block ${c.number}",
                                )
                            }
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .height(1.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant),
                        )
                    }
                }
            }
        }
    }
}
