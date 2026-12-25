package com.ansu.ai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object AnsuColors {
    val ObsidianBg = Color(0xFF07090F)
    val ObsidianSurface = Color(0xFF0F1420)
    val ObsidianElevated = Color(0xFF161E2E)
    val ObsidianHigher = Color(0xFF1E293B)

    val ElectricCyan = Color(0xFF00E5FF)
    val ElectricCyanDim = Color(0x3300E5FF)
    val NeuralViolet = Color(0xFF8B5CF6)
    val NeuralVioletDim = Color(0x338B5CF6)

    val SignalMint = Color(0xFF10B981)
    val SignalMintDim = Color(0x2810B981)
    val SignalAmber = Color(0xFFF59E0B)
    val SignalAmberDim = Color(0x2BF59E0B)
    val SignalRose = Color(0xFFEF4444)
    val SignalRoseDim = Color(0x2BEF4444)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)

    val SubtleBorder = Color(0x1AFFFFFF)
    val StrongBorder = Color(0x2EFFFFFF)
    val CyanBorder = Color(0x5900E5FF)
    val VioletBorder = Color(0x598B5CF6)
}

private val AnsuDarkColorScheme = darkColorScheme(
    primary = AnsuColors.ElectricCyan,
    onPrimary = Color(0xFF03151B),
    primaryContainer = Color(0xFF0B3542),
    onPrimaryContainer = Color(0xFFB8F6FF),
    secondary = AnsuColors.NeuralViolet,
    onSecondary = Color(0xFFF8F5FF),
    secondaryContainer = Color(0xFF2B1C4E),
    onSecondaryContainer = Color(0xFFE4D8FF),
    tertiary = AnsuColors.SignalMint,
    onTertiary = Color(0xFF042219),
    background = AnsuColors.ObsidianBg,
    onBackground = AnsuColors.TextPrimary,
    surface = AnsuColors.ObsidianSurface,
    onSurface = AnsuColors.TextPrimary,
    surfaceVariant = AnsuColors.ObsidianElevated,
    onSurfaceVariant = AnsuColors.TextSecondary,
    outline = AnsuColors.StrongBorder,
    outlineVariant = AnsuColors.SubtleBorder,
    error = AnsuColors.SignalRose,
    onError = Color(0xFFFFF5F5),
    errorContainer = Color(0xFF3E151A),
    onErrorContainer = Color(0xFFFECACA)
)

val AnsuTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp,
        color = AnsuColors.TextPrimary
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.2).sp,
        color = AnsuColors.TextPrimary
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        color = AnsuColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
        color = AnsuColors.TextPrimary
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = AnsuColors.TextPrimary
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        color = AnsuColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        color = AnsuColors.TextSecondary
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        color = AnsuColors.TextMuted
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.2.sp,
        color = AnsuColors.TextPrimary
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
        color = AnsuColors.TextSecondary
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.6.sp,
        color = AnsuColors.TextMuted
    )
)

@Composable
fun AnsuTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AnsuDarkColorScheme,
        typography = AnsuTypography,
        content = content
    )
}
