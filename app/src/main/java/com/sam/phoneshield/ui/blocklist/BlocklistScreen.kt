package com.sam.phoneshield.ui.blocklist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sam.phoneshield.PhoneShieldApp
import com.sam.phoneshield.data.NumberNormalizer
import com.sam.phoneshield.data.UserBlock
import com.sam.phoneshield.ui.AddNumberDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

private val timeFmt = SimpleDateFormat("dd MMM yyyy HH:mm", Locale.getDefault())

/**
 * The user's personal block list: search, add (FAB), remove.
 * Entries here override every other rule — including the spam database —
 * so a wrong database hit can be overridden permanently, not just for 24 h.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlocklistScreen(app: PhoneShieldApp) {
    val scope = rememberCoroutineScope()
    var blocks by remember { mutableStateOf<List<UserBlock>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var addOpen by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(tick) {
        blocks = app.db.userBlockDao().all()
    }

    val filtered = remember(blocks, query) {
        val q = NumberNormalizer.clean(query)
        if (q.isEmpty()) blocks
        else blocks.filter { it.number.contains(q) || it.note.contains(query, ignoreCase = true) }
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { addOpen = true }) {
                Icon(Icons.Filled.Add, contentDescription = "Add number")
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (filtered.isEmpty()) {
                Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (blocks.isEmpty()) "Your block list is empty" else "No matches",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (blocks.isEmpty()) {
                        Text(
                            "Add a number to block it yourself. This works offline and " +
                                "overrides everything else.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered.size) { i ->
                        val b = filtered[i]
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    NumberNormalizer.display(b.number, Locale.getDefault().country),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                if (b.note.isNotBlank()) {
                                    Text(b.note, style = MaterialTheme.typography.bodySmall)
                                }
                                if (b.addedAt > 0) {
                                    Text(timeFmt.format(Date(b.addedAt)), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        app.store.removeUserBlock(b.number)
                                        tick++
                                    }
                                },
                            ) {
                                Icon(Icons.Filled.Delete, contentDescription = "Remove ${b.number}")
                            }
                        }
                    }
                }
            }
        }
    }

    if (addOpen) {
        AddNumberDialog(app = app) { addOpen = false; tick++ }
    }
}
