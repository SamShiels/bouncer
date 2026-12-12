package com.sam.bouncer.ui.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sam.bouncer.ui.MonoText
import com.sam.bouncer.ui.PaperCard
import com.sam.bouncer.ui.Stamp
import com.sam.bouncer.ui.StampTone

/**
 * The card the warning overlay floats over the dialer: the number, how
 * many times the community has reported it, and three ways out — block
 * it for good, permit it for 24 hours, or dismiss the card. The call
 * keeps ringing behind it.
 */
@Composable
fun WarningCard(
    display: String,
    count: Int,
    onBlock: () -> Unit,
    onPermit: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PaperCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Suspected spam",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Stamp(text = "$count reports", tone = StampTone.Ink, doubleFrame = false, rotation = 0f)
                }
                MonoText(display, style = MaterialTheme.typography.headlineMedium)
                Text(
                    "The community has reported this number ${if (count == 1) "1 time" else "$count times"}. " +
                        "It is still ringing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onBlock, modifier = Modifier.weight(1f)) { Text("Block") }
                    OutlinedButton(onClick = onPermit, modifier = Modifier.weight(1f)) { Text("Permit 24 h") }
                    TextButton(onClick = onDismiss) { Text("Dismiss") }
                }
            }
        }
    }
}
