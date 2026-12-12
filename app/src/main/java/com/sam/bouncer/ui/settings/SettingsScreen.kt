package com.sam.bouncer.ui.settings

import android.content.Intent
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.data.AppSettings
import com.sam.bouncer.data.NumberNormalizer
import com.sam.bouncer.ui.CountryPickerDialog
import com.sam.bouncer.ui.MonoText
import com.sam.bouncer.ui.PageTitle
import com.sam.bouncer.ui.PaperCard
import com.sam.bouncer.ui.SectionHeader
import com.sam.bouncer.ui.Stamp
import com.sam.bouncer.ui.StampTone
import kotlinx.coroutines.launch

/**
 * The Colophon: every knob, grouped — call handling, rules, data and
 * updates, and the attribution the book deserves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: BouncerApp, launcher: ActivityResultLauncher<Intent>) {
    val settings by app.settings.state.collectAsState()
    val scope = rememberCoroutineScope()
    val roles = app.roles
    val redirection by roles.redirectionHeld
    var countryOpen by remember { mutableStateOf(false) }

    val country = settings.country
    val countryLabel = if (country.isEmpty()) {
        val detected = app.deviceCountry()
        if (detected == null) "Auto (none detected)" else "Auto — ${NumberNormalizer.nameOf(detected)} detected"
    } else {
        "+${NumberNormalizer.COUNTRY_CODE[country.uppercase()].orEmpty()} ${NumberNormalizer.nameOf(country)}"
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            PageTitle("Colophon", Modifier.padding(top = 16.dp))
        }

        item { SectionHeader("Call handling") }

        item {
            PaperCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(3.dp))
                        .clickable { countryOpen = true }
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Country code", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Turns local numbers into their international form for matching " +
                                "and storage. Auto uses the SIM or phone language.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    MonoText(
                        countryLabel,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }

        item {
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            PaperCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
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
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Block lists", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "The built-in CallShield database, the community snapshot, and any feeds " +
                            "you add are managed on the Sources tab.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        item {
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Community reports", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Opt-in. When on, Bouncer fetches a signed snapshot of numbers the " +
                                    "community has reported. What a matching call then does is " +
                                    "your choice below; by default it only warns.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = settings.communityEnabled,
                            onCheckedChange = { v ->
                                scope.launch {
                                    app.feeds.setCommunityEnabled(v)
                                }
                            },
                        )
                    }
                    OutlinedTextField(
                        value = settings.communityUrl,
                        onValueChange = { v ->
                            scope.launch {
                                app.settings.update { it.copy(communityUrl = v) }
                            }
                        },
                        label = { Text("Server URL (https://…)") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Label at", style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(
                            value = settings.communityThreshold.toString(),
                            onValueChange = { v ->
                                val n = v.filter { it.isDigit() }.toIntOrNull() ?: 0
                                scope.launch {
                                    app.settings.update { it.copy(communityThreshold = n.coerceIn(1, 100)) }
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(88.dp),
                            label = { Text("reports") },
                        )
                        Text(
                            "Label a call when this many users have reported the number.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Reported numbers",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        listOf(
                            AppSettings.COMMUNITY_ACTION_WARN to "Warn",
                            AppSettings.COMMUNITY_ACTION_BLOCK_ABOVE to "Block above",
                            AppSettings.COMMUNITY_ACTION_BLOCK_ALL to "Block all",
                        ).forEachIndexed { i, (value, label) ->
                            SegmentedButton(
                                selected = settings.communityAction == value,
                                onClick = {
                                    scope.launch { app.settings.update { it.copy(communityAction = value) } }
                                },
                                shape = SegmentedButtonDefaults.itemShape(i, 3),
                            ) { Text(label) }
                        }
                    }
                    Text(
                        when (settings.communityAction) {
                            AppSettings.COMMUNITY_ACTION_BLOCK_ALL ->
                                "Block every number in the snapshot, cut off or silenced like " +
                                    "any other block."
                            AppSettings.COMMUNITY_ACTION_BLOCK_ABOVE ->
                                "Block only when the report count is above the number below; " +
                                    "below that the call rings and gets a label."
                            else ->
                                "Never blocks. The call rings, and while it rings a card floats " +
                                    "over the dialer with the report count."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (settings.communityAction == AppSettings.COMMUNITY_ACTION_BLOCK_ABOVE) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Block above", style = MaterialTheme.typography.bodyMedium)
                            OutlinedTextField(
                                value = settings.communityBlockThreshold.toString(),
                                onValueChange = { v ->
                                    val n = v.filter { it.isDigit() }.toIntOrNull() ?: 0
                                    scope.launch {
                                        app.settings.update { it.copy(communityBlockThreshold = n.coerceIn(1, 1000)) }
                                    }
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.width(88.dp),
                                label = { Text("reports") },
                            )
                        }
                    }
                    if (settings.communityAction == AppSettings.COMMUNITY_ACTION_WARN) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Warning overlay", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (roles.overlayGranted.value)
                                        "Granted — the card is drawn over the dialer."
                                    else
                                        "Needs “Display over other apps”. Without it the warning " +
                                            "is a notification only.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (!roles.overlayGranted.value) {
                                OutlinedButton(onClick = { launcher.launch(roles.requestOverlay()) }) {
                                    Text("Enable")
                                }
                            } else {
                                Stamp(text = "Granted", tone = StampTone.Green, doubleFrame = false, rotation = 0f)
                            }
                        }
                    }
                    Text(
                        "What leaves the phone: only when you tap “Report” on a blocked call — the " +
                            "number, a random device ID Bouncer generated for itself, and the app version. " +
                            "No account, no contact data, no telemetry.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

        if (Build.MANUFACTURER.lowercase() in AGGRESSIVE_KILLERS) {
            item {
                PaperCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SectionHeader("Keeping Bouncer alive")
                        Text(
                            "This phone's OS kills background apps aggressively, and Bouncer " +
                                "needs to be woken up by every call. In your phone's settings " +
                                "(search for Bouncer, or open the phone's security app): allow " +
                                "autostart, set battery to \"No restrictions\", lock Bouncer in " +
                                "the recent-apps list, and allow its notifications. Without " +
                                "that, the first call after a kill may just ring, and the " +
                                "background feed syncs may not run.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item { SectionHeader("About") }

        item {
            PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("This book", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "How blocking works: a layered check on every incoming or outgoing call — " +
                            "emergency numbers always pass, then your block list, then your 24 h permits, " +
                            "then the spam database (exact match), then the premium-rate rule. " +
                            "When community reports are on, a call to a number the community has " +
                            "reported is checked last of all: it gets a “Suspected spam” label, and " +
                            "the call still rings. " +
                            "A blocked call is rejected or silenced, and you get a notification with " +
                            "“Permit 24 h” and “Block permanently” actions. " +
                            "Blocking happens in memory in about two seconds; no cloud, no account, " +
                            "no analytics.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "Data: the CallShield community database (MIT license, US-centric), a " +
                            "signed snapshot of community reports — served by the Bouncer report " +
                            "server, seeded from the public lists at whocallsme.co.za, " +
                            "petsplace.co.za and checkjobscam.co.za — plus the premium-rate prefix " +
                            "rule above. The snapshot is signed, and the app verifies the signature " +
                            "against a key embedded in the app before trusting it. It labels calls; " +
                            "it never blocks them. Feed numbers are community reports, not verdicts: " +
                            "if one is wrong, “Permit 24 h” lets them call back.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Stamp("No cloud", tone = StampTone.Red, doubleFrame = false, rotation = 0f)
                        Stamp("No account", tone = StampTone.Red, doubleFrame = false, rotation = 0f)
                        Stamp("No analytics", tone = StampTone.Red, doubleFrame = false, rotation = 0f)
                    }
                }
            }
        }

        item { Spacer(Modifier.height(8.dp)) }
    }

    if (countryOpen) {
        CountryPickerDialog(
            current = country,
            onPick = { iso ->
                scope.launch {
                    app.settings.update { it.copy(country = iso) }
                }
            },
            onDismiss = { countryOpen = false },
        )
    }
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

/**
 * OEMs known to freeze or kill background apps hard enough that call
 * screening cold-starts are the norm (MIUI first and foremost). The
 * "Keeping Bouncer alive" card is shown only for these; on stock Android
 * the OS starts the app for calls reliably and the card would just be
 * noise.
 */
private val AGGRESSIVE_KILLERS = setOf(
    "xiaomi", "mi", "redmi",
    "honor", "huawei",
    "oppo", "vivo", "oneplus", "realme", "meizu",
)
