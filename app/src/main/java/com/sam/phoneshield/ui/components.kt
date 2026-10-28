package com.sam.phoneshield.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sam.phoneshield.PhoneShieldApp
import com.sam.phoneshield.data.NumberNormalizer
import kotlinx.coroutines.launch

/**
 * The app's core interaction: adding a number to the personal block list.
 * Used from the home screen (quick add) and the block list screen (FAB).
 * Emergency numbers are refused.
 */
@Composable
fun AddNumberDialog(app: PhoneShieldApp, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var number by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }

    val cleaned = NumberNormalizer.clean(number)
    val isEmergency = cleaned.isNotEmpty() && cleaned in NumberNormalizer.EMERGENCY
    val valid = cleaned.isNotEmpty() && !isEmergency

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Block number") },
        text = {
            Column {
                OutlinedTextField(
                    value = number,
                    onValueChange = { number = it },
                    label = { Text("Number") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    isError = isEmergency,
                    supportingText = if (isEmergency) {
                        { Text("Emergency numbers can never be blocked") }
                    } else {
                        null
                    },
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note (optional)") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    scope.launch {
                        app.store.addUserBlock(number, note.trim())
                        onDismiss()
                    }
                },
            ) { Text("Block") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
