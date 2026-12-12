package com.sam.bouncer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.data.NumberNormalizer
import kotlinx.coroutines.launch

/**
 * Shared "Directory" primitives — paper cards, rubber stamps, dotted
 * leaders, letter tabs and rules. Every screen is built from these so
 * the whole app reads as one book.
 */

private val PaperShape = RoundedCornerShape(3.dp)

/** A sheet of paper: flat surface, sharp corners, one hairline rule around it. */
@Composable
fun PaperCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        color = containerColor,
        shape = PaperShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(content = content)
    }
}

/** Rubber-stamp tones: phonebook red, ledger green, plain ink. */
enum class StampTone { Red, Green, Ink }

/**
 * A rotated rubber stamp in uppercase monospace. [doubleFrame] gives
 * the classic double border; dense rows use a single frame.
 */
@Composable
fun Stamp(
    text: String,
    tone: StampTone = StampTone.Red,
    doubleFrame: Boolean = true,
    rotation: Float = -4f,
    modifier: Modifier = Modifier,
) {
    val color = when (tone) {
        StampTone.Red -> MaterialTheme.colorScheme.error
        StampTone.Green -> MaterialTheme.colorScheme.secondary
        StampTone.Ink -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = modifier
            .graphicsLayer { rotationZ = rotation }
            .border(1.5.dp, color, RectangleShape)
            .padding(if (doubleFrame) 2.dp else 0.dp)
            .then(if (doubleFrame) Modifier.border(1.dp, color, RectangleShape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = color,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        )
    }
}

/** A row of ink dots — the leader between a name and its entry. */
@Composable
fun DotLeader(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        val y = size.height / 2f
        var x = 0f
        while (x < size.width) {
            drawCircle(color = color, radius = 1.5f, center = Offset(x, y))
            x += 10f
        }
    }
}

/** `name ……… value` — the basic row of a directory page. */
@Composable
fun DottedLeader(
    label: String,
    value: String,
    labelStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    valueStyle: TextStyle = MaterialTheme.typography.labelMedium,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = labelStyle)
        DotLeader(Modifier.weight(1f).height(6.dp).padding(horizontal = 6.dp))
        Text(value, style = valueStyle, color = valueColor)
    }
}

/** A thick rule over a thin one — the classic book header break. */
@Composable
fun DoubleRule(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Column(modifier) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(color))
        Spacer(Modifier.height(1.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(color))
    }
}

/** A big letter over a running rule — the section index of a directory. */
@Composable
fun LetterTab(
    letter: String,
    count: Int? = null,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Text(
            letter,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(bottom = 2.dp),
        )
        Box(
            Modifier
                .weight(1f)
                .padding(start = 8.dp, bottom = 8.dp)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
        if (count != null) {
            Text(
                "$count",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, bottom = 1.dp),
            )
        }
    }
}

/** `SECTION` in red small caps with a running rule. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Box(
            Modifier
                .weight(1f)
                .padding(start = 10.dp)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}

/** A serif page title over a double rule. */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Text(text, style = MaterialTheme.typography.headlineMedium, modifier = modifier)
        Spacer(Modifier.height(6.dp))
        DoubleRule(Modifier.fillMaxWidth())
    }
}

/** Monospace text — for numbers, dates and other typewriter facts. */
@Composable
fun MonoText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = style.copy(fontFamily = FontFamily.Monospace),
        textAlign = textAlign,
        maxLines = maxLines,
    )
}

/**
 * The app's core interaction: adding a number to the personal block
 * list. Used from the cover (quick add) and the Directory (FAB).
 * [initialNumber] prefills the field — the Ledger's Block button lands
 * here with the row's number (expanded with its area code) already typed.
 *
 * The country code is picked, not typed: type `082 555 0134`, choose
 * South Africa, and the number is stored as `27825550134`. The choice is
 * persisted (it also drives matching of local numbers on incoming
 * calls); "Auto" falls back to the SIM / phone language. Numbers typed
 * with spaces, dashes or a leading '+' are all accepted — only the
 * digits matter. Emergency numbers are refused.
 */
@Composable
fun AddNumberDialog(
    app: BouncerApp,
    initialNumber: String? = null,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var number by remember { mutableStateOf(initialNumber.orEmpty()) }
    var note by remember { mutableStateOf("") }
    var country by remember { mutableStateOf(app.settings.current.country) }
    var countryOpen by remember { mutableStateOf(false) }

    val cleaned = NumberNormalizer.clean(number)
    val isEmergency = cleaned.isNotEmpty() && cleaned in NumberNormalizer.EMERGENCY
    val valid = cleaned.isNotEmpty() && !isEmergency

    val countryLabel = if (country.isEmpty()) {
        val detected = app.deviceCountry()
        if (detected == null) "Auto (none detected)" else "Auto — ${NumberNormalizer.nameOf(detected)} detected"
    } else {
        "+${NumberNormalizer.COUNTRY_CODE[country.uppercase()].orEmpty()} ${NumberNormalizer.nameOf(country)}"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Block a number", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(PaperShape)
                        .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant))
                        .clickable { countryOpen = true }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        MonoText(
                            "COUNTRY CODE",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(countryLabel, style = MaterialTheme.typography.bodyMedium)
                    }
                    MonoText("CHANGE", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                }
                OutlinedTextField(
                    value = number,
                    onValueChange = { number = it },
                    label = { Text("Number") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    isError = isEmergency,
                    supportingText = if (isEmergency) {
                        { Text("Emergency numbers can never be blocked") }
                    } else if (country.isNotEmpty()) {
                        {
                            Text("Type the local number — the +${NumberNormalizer.COUNTRY_CODE[country.uppercase()].orEmpty()} prefix is added automatically.")
                        }
                    } else {
                        null
                    },
                )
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
                        app.store.addUserBlock(number, note.trim(), country.ifBlank { app.deviceCountry() })
                        onDismiss()
                    }
                },
            ) { Text("Block") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )

    if (countryOpen) {
        CountryPickerDialog(
            current = country,
            onPick = { iso ->
                country = iso
                scope.launch { app.settings.update { it.copy(country = iso) } }
            },
            onDismiss = { countryOpen = false },
        )
    }
}

/**
 * Single-choice country list: "Auto" (detect from SIM / phone language)
 * or one of the countries [NumberNormalizer] knows how to expand.
 */
@Composable
fun CountryPickerDialog(
    current: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Your country", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PickerRow("Auto — detect from SIM or phone language", current.isEmpty()) {
                    onPick("")
                    onDismiss()
                }
                NumberNormalizer.COUNTRIES.forEach { (iso, cc) ->
                    PickerRow("${NumberNormalizer.nameOf(iso)}  ·  +$cc", current.uppercase() == iso) {
                        onPick(iso)
                        onDismiss()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PickerRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        if (selected) MonoText("●", color = MaterialTheme.colorScheme.primary)
    }
}
