// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object SaltPalette {
    // Arch Linux / Terminal Hacker Palette
    val Obsidian = Color(0xFF05070A)
    val DeepSlate = Color(0xFF0B0E14)
    val ElevatedSlate = Color(0xE610151E)
    val CardBorder = Color(0xFF4B5563)

    val ActionWhite = Color(0xFFFFFFFF)
    val ActionBlack = Color(0xFF000000)

    val SaltCyan = Color(0xFF38BDF8)
    val SaltCyanDeep = Color(0xFF0284C7)
    val SaltIndigo = Color(0xFF818CF8)
    val SaltEmerald = Color(0xFF34D399)
    val SaltAmber = Color(0xFFFBBF24)
    val SaltCoral = Color(0xFFF87171)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF9CA3AF)
    val TextMuted = Color(0xFF6B7280)
}

private val SaltDarkColorScheme = darkColorScheme(
    primary = SaltPalette.ActionWhite,
    onPrimary = SaltPalette.ActionBlack,
    primaryContainer = Color(0xFF1F2937),
    onPrimaryContainer = Color(0xFFF9FAFB),
    secondary = SaltPalette.SaltCyan,
    onSecondary = SaltPalette.ActionBlack,
    secondaryContainer = Color(0xFF161E2E),
    onSecondaryContainer = Color(0xFFE5E7EB),
    tertiary = SaltPalette.SaltEmerald,
    onTertiary = SaltPalette.ActionBlack,
    background = SaltPalette.Obsidian,
    onBackground = SaltPalette.TextPrimary,
    surface = SaltPalette.DeepSlate,
    onSurface = SaltPalette.TextPrimary,
    surfaceVariant = Color(0xFF111620),
    onSurfaceVariant = SaltPalette.TextSecondary,
    outline = SaltPalette.CardBorder,
    outlineVariant = Color(0xFF374151),
    error = SaltPalette.SaltCoral,
    onError = Color(0xFF1F0505)
)

private val SaltTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 19.sp,
        lineHeight = 25.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun SaltTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SaltDarkColorScheme,
        typography = SaltTypography
    ) {
        CompositionLocalProvider(LocalTextStyle provides SaltTypography.bodyMedium) {
            content()
        }
    }
}
