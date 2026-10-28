package com.sam.phoneshield.ui.onboarding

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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sam.phoneshield.ui.RoleState
import kotlinx.coroutines.launch

/**
 * Three steps: what the app does → grant the telecom roles → done.
 * Roles can be granted or skipped; the app degrades gracefully and the
 * same requests are available in Settings later.
 */
@Composable
fun OnboardingScreen(
    roles: RoleState,
    requestRole: ActivityResultLauncher<Intent>,
    onFinished: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState { 3 }

    // The system role dialog is async: advance the pager once a role is held.
    LaunchedEffect(roles.screeningHeld.value, roles.redirectionHeld.value) {
        if (pagerState.currentPage == 1 &&
            (roles.screeningHeld.value || roles.redirectionHeld.value)
        ) {
            pagerState.animateScrollToPage(2)
        }
    }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth()) { page ->
            when (page) {
                0 -> OnboardStep(
                    title = "Stop spam calls",
                    body = "Phone Shield blocks spam and scam calls on your " +
                        "phone. It keeps a block list on the device, checks " +
                        "every incoming call against it, and works offline.\n\n" +
                        "No account, no cloud, no analytics.",
                )
                1 -> OnboardRoles(roles, requestRole)
                2 -> OnboardDone(roles, onFinished)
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
            }
        }
    }
}

@Composable
private fun OnboardStep(title: String, body: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(16.dp))
        Text(body, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    }
}

@Composable
private fun OnboardRoles(roles: RoleState, requestRole: ActivityResultLauncher<Intent>) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Give Phone Shield the keys", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Android lets one app screen calls and one app redirect them. " +
                "Phone Shield asks for both. You can change this in system " +
                "Settings anytime.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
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
        Spacer(Modifier.height(12.dp))
        RoleRow(
            label = "Call redirection",
            sub = "Silently forwards blocked calls to your voicemail",
            granted = roles.redirectionHeld.value,
            unavailable = false,
            onRequest = { requestRole.launch(roles.requestRedirection()) },
        )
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
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            val subText = if (unavailable) "Not available on this Android version" else sub
            Text(subText, style = MaterialTheme.typography.bodySmall)
        }
        if (granted) {
            Text("Granted", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        } else if (!unavailable) {
            OutlinedButton(onClick = onRequest) { Text("Grant") }
        }
    }
}

@Composable
private fun OnboardDone(roles: RoleState, onFinished: () -> Unit) {
    val screening = if (roles.screeningHeld.value) "active" else "not active"
    val redirection = if (roles.redirectionHeld.value) "active" else "not active"
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("You're set up", style = MaterialTheme.typography.headlineMedium)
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
