package com.geminilive.translator.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object TranslatorColors {
    val Background = Color(0xFF0B1120)
    val BackgroundElevated = Color(0xFF0F172A)
    val CardSurface = Color(0xFF131C31)
    val CardSurfaceHigh = Color(0xFF1B2740)
    val InputSurface = Color(0xFF1E293B)

    val BorderSubtle = Color(0x1CFFFFFF)
    val BorderMuted = Color(0x3394A3B8)
    val BorderSky = Color(0x7338BDF8)
    val BorderEmerald = Color(0x9410B981)
    val BorderAmber = Color(0x66F59E0B)
    val BorderError = Color(0x66F87171)

    val SkyAccent = Color(0xFF38BDF8)
    val SkyAccentDim = Color(0x2638BDF8)
    val SkyTextSoft = Color(0xFF7DD3FC)

    val EmeraldAccent = Color(0xFF10B981)
    val EmeraldAccentDim = Color(0x2410B981)
    val EmeraldTextSoft = Color(0xFF6EE7B7)

    val AmberWarning = Color(0xFFF59E0B)
    val AmberWarningDim = Color(0x24F59E0B)
    val AmberTextSoft = Color(0xFFFDE68A)

    val ErrorRed = Color(0xFFF87171)
    val ErrorRedDim = Color(0x24EF4444)
    val ErrorTextSoft = Color(0xFFFECACA)

    val PrimaryActionBlue = Color(0xFF2563EB)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFFCBD5E1)
    val TextMuted = Color(0xFF94A3B8)
    val TextSubtle = Color(0xFF64748B)
}

private val TranslatorDarkColorScheme = darkColorScheme(
    primary = TranslatorColors.SkyAccent,
    onPrimary = Color(0xFF062033),
    primaryContainer = Color(0xFF0E334D),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = TranslatorColors.EmeraldAccent,
    onSecondary = Color(0xFF04261B),
    secondaryContainer = Color(0xFF0A3327),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = TranslatorColors.AmberWarning,
    onTertiary = Color(0xFF2E1B02),
    background = TranslatorColors.Background,
    onBackground = TranslatorColors.TextPrimary,
    surface = TranslatorColors.CardSurface,
    onSurface = TranslatorColors.TextPrimary,
    surfaceVariant = TranslatorColors.InputSurface,
    onSurfaceVariant = TranslatorColors.TextMuted,
    surfaceContainerLowest = TranslatorColors.Background,
    surfaceContainerLow = TranslatorColors.BackgroundElevated,
    surfaceContainer = TranslatorColors.CardSurface,
    surfaceContainerHigh = TranslatorColors.CardSurfaceHigh,
    surfaceContainerHighest = TranslatorColors.InputSurface,
    outline = TranslatorColors.BorderMuted,
    outlineVariant = TranslatorColors.BorderSubtle,
    error = TranslatorColors.ErrorRed,
    onError = Color(0xFF3B0909),
    errorContainer = Color(0xFF3F1519),
    onErrorContainer = TranslatorColors.ErrorTextSoft
)

private val TranslatorTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 19.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal
    ),
    bodyMedium = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 19.5.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Normal
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold
    ),
    labelMedium = TextStyle(
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium
    )
)

@Composable
fun TranslatorTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = TranslatorDarkColorScheme,
        typography = TranslatorTypography,
        content = content
    )
}
