package com.skydive.fold.ui.theme

import androidx.compose.ui.graphics.Color

object SkydiveColors {
    // Dark Mode — Skydive Obsidian
    val DarkBg = Color(0xFF09090B)
    val DarkSurface = Color(0xFF121216)
    val DarkSurfaceElevated = Color(0xFF1A1A21)
    val DarkBorder = Color(0xFF262630)
    val DarkTextPrimary = Color(0xFFFAFAFA)
    val DarkTextSecondary = Color(0xFFA1A1AA)
    val DarkAccent = Color(0xFF38BDF8)       // Skydive Sky Cyan
    val DarkAccentIndigo = Color(0xFF818CF8) // Subtle secondary aura

    // Light Mode — Skydive Cloud (WCAG AA >= 4.5:1 text contrast on #FFFFFF / #F8FAFC)
    val LightBg = Color(0xFFF8FAFC)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceElevated = Color(0xFFF1F5F9)
    val LightBorder = Color(0xFFE2E8F0)
    val LightTextPrimary = Color(0xFF0F172A)
    val LightTextSecondary = Color(0xFF475569)
    val LightAccent = Color(0xFF0369A1)      // WCAG AA (5.9:1 on white)
    val LightAccentIndigo = Color(0xFF4338CA) // WCAG AA (7.5:1 on white)

    // Semantic Status Tokens (high legibility on dark & light)
    val Emerald = Color(0xFF16A34A)          // Layer 0 Local Fast-Path / Ready
    val Violet = Color(0xFF8B5CF6)           // Layer 1 Local NPU
    val Sky = Color(0xFF0EA5E9)              // Layer 2 Cloud Frontier
    val Amber = Color(0xFFD97706)            // Guidance / Confirmation / Warning
    val Rose = Color(0xFFDC2626)             // Stop / Kill Switch / Error

    // Frosted Translucent Floating Pill (Always obsidian-frosted for crisp legibility over any app)
    val PillBackground = Color(0xEB111116)
    val PillSurface = Color(0xFF1C1C24)
    val PillBorder = Color(0x2EFFFFFF)
}
