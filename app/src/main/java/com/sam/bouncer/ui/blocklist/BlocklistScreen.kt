package com.sam.bouncer.ui.blocklist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.data.NumberNormalizer
import com.sam.bouncer.data.UserBlock
import com.sam.bouncer.ui.AddNumberDialog
import com.sam.bouncer.ui.LetterTab
import com.sam.bouncer.ui.MonoText
import com.sam.bouncer.ui.PageTitle
import com.sam.bouncer.ui.Stamp
import com.sam.bouncer.ui.StampTone
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val timeFmt = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())

/**
 * The Directory: every number the user has blocked, indexed by first
 * digit like an old exchange book. Entries are typed in monospace,
 * carry a note and a red BLOCKED stamp; deleting one is a tap on the
 * scissors.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlocklistScreen(app: BouncerApp) {
    val scope = rememberCoroutineScope()
    var blocks by remember { mutableStateOf<List<UserBlock>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var addOpen by remember { mutableStateOf(false) }
    var prefill by remember { mutableStateOf<String?>(null) }

    // One-shot prefill from the Ledger's Block button (app.pendingAdd):
    // consume it when this screen composes — fresh or restored from the
    // back stack — and open the dialog with the number already typed.
    LaunchedEffect(Unit) {
        app.pendingAdd.value?.let { prefill = it; addOpen = true }
        app.pendingAdd.value = null
    }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(tick) {
        blocks = app.db.userBlockDao().all()
    }

    val filtered = remember(blocks, query) {
        val q = NumberNormalizer.clean(query)
        if (q.isEmpty()) blocks
        else blocks.filter { it.number.contains(q) || it.note.contains(query, ignoreCase = true) }
    }

    // Index the directory by the first digit of each stored number.
    val sections = remember(filtered) {
        filtered
            .groupBy { it.number.firstOrNull()?.uppercaseChar() ?: '#' }
            .toSortedMap()
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { addOpen = true }) {
                Icon(Icons.Filled.Add, contentDescription = "Add number")
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PageTitle("The Directory", Modifier.padding(horizontal = 16.dp, vertical = 16.dp))

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Look up a number") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )

            if (sections.isEmpty()) {
                Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (blocks.isEmpty()) "The directory is empty" else "No matches",
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (blocks.isEmpty()) {
                        Text(
                            "Add a number to block it yourself. This works offline and " +
                                "overrides everything else.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    sections.forEach { (letter, entries) ->
                        item {
                            LetterTab(letter.toString(), entries.size, Modifier.padding(top = 12.dp))
                        }
                        items(entries.size) { i ->
                            val b = entries[i]
                            DirectoryEntryRow(b, app.deviceCountry(), onDelete = {
                                scope.launch {
                                    app.store.removeUserBlock(b.number)
                                    tick++
                                }
                            })
                        }
                    }
                }
            }
        }
    }

    if (addOpen) {
        AddNumberDialog(app = app, initialNumber = prefill) { addOpen = false; prefill = null; tick++ }
    }
}

@Composable
private fun DirectoryEntryRow(b: UserBlock, country: String?, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            MonoText(
                NumberNormalizer.displayExpanded(b.number, country),
                style = MaterialTheme.typography.titleMedium,
            )
            if (b.note.isNotBlank()) {
                Text(
                    "“${b.note}”",
                    style = MaterialTheme.typography.bodySmall
                        .copy(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (b.addedAt > 0) {
                MonoText(
                    timeFmt.format(Date(b.addedAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Stamp(
            "Blocked",
            tone = StampTone.Red,
            doubleFrame = false,
            rotation = 0f,
        )
        IconButton(
            onClick = onDelete,
        ) {
            Icon(Icons.Filled.Delete, contentDescription = "Remove ${b.number}")
        }
    }
}
