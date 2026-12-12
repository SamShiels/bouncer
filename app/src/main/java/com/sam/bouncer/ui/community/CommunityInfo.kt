package com.sam.bouncer.ui.community

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/** The open-source repository holding the database, the server, and the app. */
const val REPO_URL = "https://github.com/SamShiels/phone-shield"

/**
 * The shared explainer for community reports: what the app shares, how the
 * shared list stays private and trustworthy, and where to read the code.
 * Rendered on the onboarding page and on the Sources page so both tell the
 * same story. Deliberately free of crypto and database jargon.
 */
@Composable
fun CommunityInfo(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "When you block a call and tap Report, Bouncer adds one small line to a " +
                "shared community list: the number, plus a scrambled ID for your phone " +
                "and a scrambled ID for your internet connection. The scrambling is " +
                "one-way — nobody, not even us, can turn those IDs back into your real " +
                "phone or address.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "The scrambled IDs let the list count how often one phone has reported, so " +
                "a single phone can't flood it with fake reports — without the list ever " +
                "knowing whose phone it is. Even if the whole list leaked, it couldn't " +
                "be turned into a record of who reported what. The number you report is " +
                "the only thing sent as-is: the list is a public record of reported " +
                "numbers.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "Each night the reports are merged into a new list, and your phone checks " +
                "that the list it downloads is exactly what the server published — so it " +
                "can tell if anyone tampered with it along the way.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "What that list does when a call comes in is your choice, and the default " +
                "is the gentlest: the call rings, and while it rings a card floats over " +
                "the dialer showing how many times the community has reported the number. " +
                "In the Colophon you can instead let it block — only numbers reported " +
                "more than a count you choose, or every reported number.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "The list, the server, and this app are open source.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "github.com/SamShiels/phone-shield",
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL))) }
            },
        )
    }
}
