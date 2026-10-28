package com.sam.phoneshield.ui.settings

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sam.phoneshield.PhoneShieldApp
import com.sam.phoneshield.data.AppSettings
import kotlinx.coroutines.launch

/**
 * Every knob, grouped:
 *  Call handling — reject vs silence, silent forward + voicemail number
 *  Rules — SA premium-rate prefix rule
 *  Data & updates — feeds, sync cadence, network constraint
 *  About — attribution and the South African data situation
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: PhoneShieldApp, launcher: ActivityResultLauncher<Intent>) {
    val settings by app.settings.state.collectAsState()
    val scope = rememberCoroutineScope()
    val roles = app.roles
    val redirection by roles.redirectionHeld
    var url by remember(settings.customUrl) { mutableStateOf(settings.customUrl) }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { SectionHeader("Call handling") }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("When a number is blocked", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionChoice(
                            label = "Reject",
                            selected = settings.blockAction == AppSettings.ACTION_REJECT,
                            modifier = Modifier.weight(1f),
                        ) {
                            scope.launch {
                                app.settings.update { it.copy(blockAction = AppSettings.ACTION_REJECT) }
                            }
                        }
                        ActionChoice(
                            label = "Silence",
                            selected = settings.blockAction == AppSettings.ACTION_SILENCE,
                            modifier = Modifier.weight(1f),
                        ) {
                            scope.launch {
                                app.settings.update { it.copy(blockAction = AppSettings.ACTION_SILENCE) }
                            }
                        }
                    }
                    Text(
                        "Reject cuts the call off. Silence lets it connect without ringing — " +
                            "you see a notification and answer or hang up.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Either way you get a notification with “Permit 24 h” and “Block permanently”.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Silent forward to voicemail", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Blocked calls go straight to your voicemail (needs the call-redirection role).",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = settings.silentForward,
                            onCheckedChange = { v ->
                                scope.launch {
                                    app.settings.update { it.copy(silentForward = v) }
                                }
                            },
                        )
                    }
                    OutlinedTextField(
                        value = settings.voicemail,
                        onValueChange = { v ->
                            scope.launch {
                                app.settings.update { it.copy(voicemail = v) }
                            }
                        },
                        label = { Text("Voicemail number") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!redirection) {
                        TextButton(
                            onClick = { launcher.launch(roles.requestRedirection()) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Grant call-redirection role") }
                    }
                }
            }
        }

        item { SectionHeader("Rules") }

        item {
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Premium-rate prefixes", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Treat 087x, 091x, 092x numbers as premium (ICASA rates) and block them.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = settings.premiumRules,
                        onCheckedChange = { v ->
                            scope.launch {
                                app.settings.update { it.copy(premiumRules = v) }
                            }
                        },
                    )
                }
            }
        }

        item { SectionHeader("Data & updates") }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("CallShield community DB", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "51k+ reported spam numbers (mostly US). Free, MIT-licensed, bundled offline.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = settings.callShieldEnabled,
                            onCheckedChange = { v ->
                                scope.launch {
                                    app.settings.update { it.copy(callShieldEnabled = v) }
                                    app.syncNow()
                                }
                            },
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Custom feed (SA community list)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Any URL serving a text list (one number per line) or JSON array. " +
                                    "List numbers as +27… for best coverage.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = settings.customEnabled,
                            onCheckedChange = { v ->
                                scope.launch {
                                    app.settings.update { it.copy(customEnabled = v, customUrl = url) }
                                    app.syncNow()
                                }
                            },
                        )
                    }
                    OutlinedTextField(
                        value = url,
                        onValueChange = {
                            url = it
                            scope.launch {
                                app.settings.update { it.copy(customUrl = url) }
                            }
                        },
                        label = { Text("Feed URL (https://…)") },
                        singleLine = true,
                        enabled = settings.customEnabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Sync automatically", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Check for feed updates in the background.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = settings.autoSync,
                            onCheckedChange = { v ->
                                scope.launch {
                                    app.settings.update { it.copy(autoSync = v) }
                                    app.schedulePeriodic()
                                }
                            },
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Every", style = MaterialTheme.typography.bodyMedium)
                        SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                            listOf(6, 12, 24).forEach { h ->
                                SegmentedButton(
                                    selected = settings.syncHours == h,
                                    onClick = {
                                        scope.launch {
                                            app.settings.update { it.copy(syncHours = h) }
                                            app.schedulePeriodic()
                                        }
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = listOf(6, 12, 24).indexOf(h),
                                        count = 3,
                                    ),
                                ) {
                                    Text("${h} h")
                                }
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Wi-Fi only", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Never download feed updates on mobile data.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = settings.wifiOnly,
                            onCheckedChange = { v ->
                                scope.launch {
                                    app.settings.update { it.copy(wifiOnly = v) }
                                    app.schedulePeriodic()
                                }
                            },
                        )
                    }
                    Button(
                        onClick = { app.syncNow() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Check for updates now") }
                }
            }
        }

        item { SectionHeader("About") }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Phone Shield", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "How blocking works: a layered check on every incoming or outgoing call — " +
                            "emergency numbers always pass, then your block list, then your 24 h permits, " +
                            "then the spam database (exact match), then the premium-rate rule. " +
                            "A blocked call is rejected or silenced, and you get a notification with " +
                            "“Permit 24 h” and “Block permanently” actions. " +
                            "Blocking happens in memory in about two seconds; no cloud, no account, " +
                            "no analytics.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "Data: CallShield community database (MIT license, US-centric — very few " +
                            "South African numbers) plus the premium-rate prefix rule above. " +
                            "No comprehensive public South African spam database exists, so the " +
                            "personal block list and the custom feed slot are first-class features, " +
                            "not afterthoughts.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun ActionChoice(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
    }
}
