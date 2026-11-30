package com.sam.bouncer.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * "The Directory" — Bouncer's look is a paper phonebook: warm cream
 * paper, near-black ink, phonebook-red stamps, ledger green, serif
 * display type and typewriter (monospace) figures. Dark mode is the
 * same book read by lamplight. Corners are sharp like paper cuts and
 * rules are thin like ledger lines.
 */

private val PaperLight = lightColorScheme(
    primary = Color(0xFFAE2B28), // phonebook red
    onPrimary = Color(0xFFFFF6EC),
    primaryContainer = Color(0xFFF4D3C9),
    onPrimaryContainer = Color(0xFF551412),
    secondary = Color(0xFF40684F), // ledger green
    onSecondary = Color(0xFFF0F6EE),
    secondaryContainer = Color(0xFFD2E4CF),
    onSecondaryContainer = Color(0xFF1C3526),
    tertiary = Color(0xFF9A6D1C), // brass
    onTertiary = Color(0xFFFFF7E4),
    tertiaryContainer = Color(0xFFF2E0B0),
    onTertiaryContainer = Color(0xFF45300A),
    background = Color(0xFFF5F0E1), // aged paper
    onBackground = Color(0xFF262119), // ink
    surface = Color(0xFFFAF6EA),
    onSurface = Color(0xFF262119),
    surfaceVariant = Color(0xFFECE5D2),
    onSurfaceVariant = Color(0xFF5D5545),
    error = Color(0xFFA32826),
    onError = Color(0xFFFFF3EF),
    errorContainer = Color(0xFFF2D1C8),
    onErrorContainer = Color(0xFF4F1512),
    outline = Color(0xFFB7AB8F),
    outlineVariant = Color(0xFFD8CFB6), // faint ledger rules
    inverseSurface = Color(0xFF262119),
    inverseOnSurface = Color(0xFFF5F0E1),
)

private val MidnightDark = darkColorScheme(
    primary = Color(0xFFE2635C),
    onPrimary = Color(0xFF33100D),
    primaryContainer = Color(0xFF641F1B),
    onPrimaryContainer = Color(0xFFF4D3C9),
    secondary = Color(0xFF86B29A),
    onSecondary = Color(0xFF0E2418),
    secondaryContainer = Color(0xFF264534),
    onSecondaryContainer = Color(0xFFCFE6D2),
    tertiary = Color(0xFFD3A854),
    onTertiary = Color(0xFF332306),
    tertiaryContainer = Color(0xFF4A3714),
    onTertiaryContainer = Color(0xFFEFDBA6),
    background = Color(0xFF15120D),
    onBackground = Color(0xFFEDE3CC),
    surface = Color(0xFF1E1A13),
    onSurface = Color(0xFFEDE3CC),
    surfaceVariant = Color(0xFF2A251B),
    onSurfaceVariant = Color(0xFFB3A88E),
    error = Color(0xFFE2635C),
    onError = Color(0xFF33100D),
    errorContainer = Color(0xFF641F1B),
    onErrorContainer = Color(0xFFF4D3C9),
    outline = Color(0xFF4C4636),
    outlineVariant = Color(0xFF37321F),
    inverseSurface = Color(0xFFEDE3CC),
    inverseOnSurface = Color(0xFF15120D),
)

val BouncerTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 44.sp,
        lineHeight = 50.sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 42.sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 19.sp,
        lineHeight = 24.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 19.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.1.sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        letterSpacing = 1.2.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        letterSpacing = 1.1.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        letterSpacing = 1.sp,
    ),
)

private val BouncerShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(3.dp),
    medium = RoundedCornerShape(4.dp),
    large = RoundedCornerShape(4.dp),
    extraLarge = RoundedCornerShape(4.dp),
)

@Composable
fun BouncerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) MidnightDark else PaperLight
    MaterialTheme(
        colorScheme = colorScheme,
        typography = BouncerTypography,
        shapes = BouncerShapes,
        content = content,
    )
}
