// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying or distribution is strictly prohibited.

package com.saltos.launcher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object SaltPalette {
    val Obsidian = Color(0xFF0A0D14)
    val DeepSlate = Color(0xFF111622)
    val ElevatedSlate = Color(0xFF192132)
    val CardBorder = Color(0xFF26324A)

    val SaltCyan = Color(0xFF38BDF8)
    val SaltCyanDeep = Color(0xFF0284C7)
    val SaltIndigo = Color(0xFF818CF8)
    val SaltEmerald = Color(0xFF34D399)
    val SaltAmber = Color(0xFFFBBF24)
    val SaltCoral = Color(0xFFF87171)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

private val SaltDarkColorScheme = darkColorScheme(
    primary = SaltPalette.SaltCyan,
    onPrimary = Color(0xFF04131E),
    primaryContainer = Color(0xFF0C2E47),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = SaltPalette.SaltIndigo,
    onSecondary = Color(0xFF0F1230),
    secondaryContainer = Color(0xFF1E224A),
    onSecondaryContainer = Color(0xFFE0E7FF),
    tertiary = SaltPalette.SaltEmerald,
    onTertiary = Color(0xFF032117),
    background = SaltPalette.Obsidian,
    onBackground = SaltPalette.TextPrimary,
    surface = SaltPalette.DeepSlate,
    onSurface = SaltPalette.TextPrimary,
    surfaceVariant = SaltPalette.ElevatedSlate,
    onSurfaceVariant = SaltPalette.TextSecondary,
    outline = SaltPalette.CardBorder,
    outlineVariant = Color(0xFF1E293B),
    error = SaltPalette.SaltCoral,
    onError = Color(0xFF2B0707)
)

private val SaltTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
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
        typography = SaltTypography,
        content = content
    )
}
