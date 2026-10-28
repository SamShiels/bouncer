package com.sam.phoneshield.ui.log

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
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
import com.sam.phoneshield.PhoneShieldApp
import com.sam.phoneshield.data.BlockedCall
import com.sam.phoneshield.data.NumberNormalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

private val timeFmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())

/**
 * Every call the app blocked or silenced, most recent first.
 * Per row:
 *  - "Permit 24 h": the number gets a temporary allow (false-positive fix)
 *  - "Block": the number moves into the permanent personal block list
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockedLogScreen(app: PhoneShieldApp) {
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf<List<BlockedCall>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(tick) {
        log = app.db.blockedCallDao().recent(50)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Blocked calls") },
                actions = {
                    if (log.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    app.db.blockedCallDao().clear()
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
                Text("No blocked calls yet", style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(log.size) { i ->
                    val c = log[i]
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                NumberNormalizer.display(c.number, Locale.getDefault().country),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text("${c.reason} · ${timeFmt.format(Date(c.ts))}", style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(
                            onClick = {
                                scope.launch {
                                    app.store.tempAllow(c.number, 24 * 3600 * 1000L)
                                    tick++
                                }
                            },
                        ) {
                            Icon(
                                Icons.Filled.PersonAdd,
                                contentDescription = "Permit ${c.number} for 24 hours",
                            )
                        }
                        IconButton(
                            onClick = {
                                scope.launch {
                                    app.store.addUserBlock(c.number, "From blocked log")
                                    tick++
                                }
                            },
                        ) {
                            Icon(
                                Icons.Filled.Block,
                                contentDescription = "Block ${c.number} permanently",
                            )
                        }
                    }
                }
            }
        }
    }
}
