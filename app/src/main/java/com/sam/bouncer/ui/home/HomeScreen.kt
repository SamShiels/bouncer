package com.sam.bouncer.ui.home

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.data.CallLog
import com.sam.bouncer.data.NumberNormalizer
import com.sam.bouncer.ui.AddNumberDialog
import com.sam.bouncer.ui.DoubleRule
import com.sam.bouncer.ui.MonoText
import com.sam.bouncer.ui.PaperCard
import com.sam.bouncer.ui.SectionHeader
import com.sam.bouncer.ui.Stamp
import com.sam.bouncer.ui.StampTone

private data class HomeData(
    val recent: List<CallLog>,
)

private suspend fun loadHomeData(app: BouncerApp): HomeData {
    return HomeData(app.db.callLogDao().recent(3))
}

/**
 * The cover page: the book's title, whether protection is active, and a
 * glance at the recent ledger entries.
 */
@Composable
fun HomeScreen(app: BouncerApp, launcher: ActivityResultLauncher<Intent>) {
    val settings by app.settings.state.collectAsState()
    val roles = app.roles
    val screening by roles.screeningHeld
    val redirection by roles.redirectionHeld
    val screeningAvailable by roles.screeningAvailable

    var data by remember { mutableStateOf<HomeData?>(null) }
    var addOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { data = loadHomeData(app) }

    val active = screening || (redirection && settings.silentForward)

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            // Title of the book, like the cover of a phone directory.
            Column(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Bouncer", style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(8.dp))
                DoubleRule(Modifier.width(120.dp))
                Spacer(Modifier.height(12.dp))
                Text(
                    "The phonebook for people who can't call you.",
                    style = MaterialTheme.typography.titleMedium
                        .copy(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                Stamp(
                    text = if (active) "Protected" else "Unprotected",
                    tone = if (active) StampTone.Green else StampTone.Red,
                )
            }
        }

        item {
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeader("Protection")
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
            PaperCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Your directory", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Numbers you block yourself. They beat everything — even the database.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { addOpen = true }) { Text("Add number") }
                }
            }
        }

        item {
            val recent = data?.recent.orEmpty()
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader("Recent entries")
                    if (recent.isEmpty()) {
                        Text("Nothing in the ledger yet.", style = MaterialTheme.typography.bodySmall)
                    }
                    recent.forEach { c ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                MonoText(
                                    NumberNormalizer.displayExpanded(c.number, app.deviceCountry()),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                val label = when {
                                    !c.blocked -> "Rang"
                                    c.direction == "out" -> "Redirected to voicemail"
                                    else -> c.reason
                                }
                                Text(
                                    label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Stamp(
                                if (c.blocked) "Blocked" else "Rang",
                                tone = if (c.blocked) StampTone.Red else StampTone.Ink,
                                doubleFrame = false,
                                rotation = 0f,
                            )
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
