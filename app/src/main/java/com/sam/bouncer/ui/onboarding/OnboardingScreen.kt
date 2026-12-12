package com.sam.bouncer.ui.onboarding

import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.ui.DoubleRule
import com.sam.bouncer.ui.PaperCard
import com.sam.bouncer.ui.RoleState
import com.sam.bouncer.ui.Stamp
import com.sam.bouncer.ui.StampTone
import com.sam.bouncer.ui.community.CommunityInfo
import kotlinx.coroutines.launch

/**
 * The title page: what the book is, the keys it needs, the community list,
 * and whether it's protecting. Four pages, like the endpapers of a directory.
 *
 * Must be a Scaffold (same as AppNav): it provides the color-scheme
 * background and LocalContentColor. Without it, text falls back to
 * LocalContentColor's default (black) on a solid window background and
 * the whole screen reads as blank.
 */
@Composable
fun OnboardingScreen(
    app: BouncerApp,
    roles: RoleState,
    requestRole: ActivityResultLauncher<Intent>,
    onFinished: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState { 4 }

    // The system role dialog is async: advance the pager once a role is held.
    LaunchedEffect(roles.screeningHeld.value, roles.redirectionHeld.value) {
        if (pagerState.currentPage == 1 &&
            (roles.screeningHeld.value || roles.redirectionHeld.value)
        ) {
            pagerState.animateScrollToPage(2)
        }
    }

    Scaffold { innerPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // weight(1f): bound the pager to the space left by the dots and
            // buttons below, so a long page (the community list) scrolls
            // instead of pushing the buttons off-screen.
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth().weight(1f)) { page ->
                when (page) {
                    0 -> TitlePage()
                    1 -> KeysPage(roles, requestRole)
                    2 -> CommunityPage(app)
                    3 -> DonePage(roles, onFinished)
                }
            }

            // Page dots, like the corner of a book page.
            Row(
                Modifier.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(4) { i ->
                    Box(
                        Modifier
                            .size(6.dp)
                            .background(
                                if (i == pagerState.currentPage) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant,
                            ),
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (pagerState.currentPage > 0) {
                    OutlinedButton(onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) } }) {
                        Text("Back")
                    }
                }
                Spacer(Modifier.weight(1f))
                when (pagerState.currentPage) {
                    0 -> Button(onClick = { scope.launch { pagerState.animateScrollToPage(1) } }) { Text("Continue") }
                    1 -> Button(onClick = { scope.launch { pagerState.animateScrollToPage(2) } }) { Text("Continue") }
                    2 -> Button(onClick = { scope.launch { pagerState.animateScrollToPage(3) } }) { Text("Continue") }
                }
            }
        }
    }
}

@Composable
private fun TitlePage() {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Bouncer", style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(8.dp))
        DoubleRule(Modifier.width(110.dp))
        Spacer(Modifier.height(14.dp))
        Text(
            "The phonebook for people who can't call you.",
            style = MaterialTheme.typography.titleMedium
                .copy(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Bouncer blocks spam and scam calls on your " +
                "phone. It keeps a block list on the device, checks " +
                "every incoming call against it, and works offline.\n\n" +
                "No account, no cloud, no analytics.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun KeysPage(roles: RoleState, requestRole: ActivityResultLauncher<Intent>) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Give Bouncer the keys", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        DoubleRule(Modifier.width(72.dp))
        Spacer(Modifier.height(12.dp))
        Text(
            "Android lets one app screen calls and one app redirect them. " +
                "Bouncer asks for both. You can change this in system " +
                "Settings anytime.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        PaperCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                RoleRow(
                    label = "Call screening",
                    sub = "Rejects or labels spam calls (Android 11+)",
                    granted = roles.screeningHeld.value,
                    unavailable = !roles.screeningAvailable.value,
                    onRequest = {
                        val intent = roles.requestScreening()
                        if (intent != null) requestRole.launch(intent)
                    },
                )
                RoleRow(
                    label = "Call redirection",
                    sub = "Silently forwards blocked calls to your voicemail",
                    granted = roles.redirectionHeld.value,
                    unavailable = false,
                    onRequest = { requestRole.launch(roles.requestRedirection()) },
                )
                RoleRow(
                    label = "Warning overlay",
                    sub = "Shows a “suspected spam” card, with the report count, over the dialer",
                    granted = roles.overlayGranted.value,
                    unavailable = false,
                    onRequest = { requestRole.launch(roles.requestOverlay()) },
                )
            }
        }
    }
}

@Composable
private fun RoleRow(
    label: String,
    sub: String,
    granted: Boolean,
    unavailable: Boolean,
    onRequest: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            val subText = if (unavailable) "Not available on this Android version" else sub
            Text(
                subText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        if (granted) {
            Stamp("Granted", tone = StampTone.Green, doubleFrame = false, rotation = 0f)
        } else if (!unavailable) {
            OutlinedButton(onClick = onRequest) { Text("Grant") }
        }
    }
}

@Composable
private fun DonePage(roles: RoleState, onFinished: () -> Unit) {
    val screening = if (roles.screeningHeld.value) "active" else "not active"
    val redirection = if (roles.redirectionHeld.value) "active" else "not active"
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("You're set up", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        DoubleRule(Modifier.width(72.dp))
        Spacer(Modifier.height(16.dp))
        Stamp(
            text = if (roles.anyProtectionActive) "Protected" else "Unprotected",
            tone = if (roles.anyProtectionActive) StampTone.Green else StampTone.Red,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Call screening: $screening\nCall redirection: $redirection\n\n" +
                "Blocked calls are logged in the app, and a notification " +
                "offers a quick 'permit for 24 hours' if a real person was " +
                "blocked by mistake.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        if (!roles.anyProtectionActive) {
            Spacer(Modifier.height(12.dp))
            Text(
                "No roles granted yet — calls will still ring. " +
                    "You can grant them later in Settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(24.dp))
        Button(onClick = onFinished, modifier = Modifier.fillMaxWidth()) { Text("Start protecting") }
    }
}

/**
 * The community list: what it is, how it keeps personal data out of the
 * database, and the on/off switch. Longer than the other pages, so it scrolls.
 * Enabling with a blank server URL fills in the public default
 * (FeedManager.setCommunityEnabled), so the toggle works out of the box.
 */
@Composable
private fun CommunityPage(app: BouncerApp) {
    val scope = rememberCoroutineScope()
    val settings by app.settings.state.collectAsState()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("The community list", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        DoubleRule(Modifier.width(72.dp))
        Spacer(Modifier.height(12.dp))
        CommunityInfo()
        Spacer(Modifier.height(16.dp))
        PaperCard(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("On by default", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Bouncer downloads the community's list of reported numbers. By " +
                            "default a matching call still rings — a card just shows how often " +
                            "the number has been reported. Switch it off here or any time on " +
                            "the Sources tab, and choose in the Colophon whether it should " +
                            "block.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.communityEnabled,
                    onCheckedChange = { v -> scope.launch { app.feeds.setCommunityEnabled(v) } },
                )
            }
        }
    }
}
