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
 * The shared explainer for community reports: what the app sends, how the
 * salted hashing keeps personal data out of the database, why the nightly
 * snapshot can be trusted, and where to read the code. Rendered on the
 * onboarding page and on the Sources page so both tell the same story.
 */
@Composable
fun CommunityInfo(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "When you block a call and tap Report, Bouncer sends one small line to a public " +
                "community database: the number, a one-way fingerprint of this device, and a " +
                "fingerprint of your network address. Each night the reports are merged into a " +
                "list that the server signs with a private key. Your phone checks that " +
                "signature against a key built into the app, so nobody in between can forge or " +
                "alter the list.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "The fingerprints are SHA-256 hashes mixed with a secret salt that only the server " +
                "holds. The same device always makes the same fingerprint, so the database can " +
                "deduplicate and rate-limit — but the original device ID and address never " +
                "reach the database, and even a full database leak cannot be turned back into a " +
                    "list of who reported what. The number itself is sent as-is: the list is a " +
                    "public record of reported numbers.",
                style = MaterialTheme.typography.bodyMedium,
            )
        Text(
            "What that record does to a call is your choice, and the default is the gentlest: " +
                "the call rings, and while it rings a card floats over the dialer showing how " +
                "many times the community has reported the number. In the Colophon you can " +
                "instead let it block — only numbers above a report count you choose, or every " +
                "reported number.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "The database, the server, and this app are open source.",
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
