package com.skydive.fold.ui.theme

import androidx.compose.ui.graphics.Color

object SkydiveColors {
    // Dark Mode — Cozy Pip Night (warm velvet plum-indigo & soft pastel lavender-sky)
    val DarkBg = Color(0xFF1E1D30)
    val DarkSurface = Color(0xFF28273E)
    val DarkSurfaceElevated = Color(0xFF363450)
    val DarkBorder = Color(0xFF545172)
    val DarkTextPrimary = Color(0xFFFFFDF9)
    val DarkTextSecondary = Color(0xFFD0CEE2)
    val DarkAccent = Color(0xFFC6B9FF)       // Cozy Pip Lavender-Iris
    val DarkAccentIndigo = Color(0xFF7DD3FC) // Pastel Sky Blue companion

    // Light Mode — Cozy Pip Paper (warm storybook cream paper & soft lavender mist)
    val LightBg = Color(0xFFFFFDF8)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceElevated = Color(0xFFF3F0FA)
    val LightBorder = Color(0xFFE4DEF2)
    val LightTextPrimary = Color(0xFF222136)
    val LightTextSecondary = Color(0xFF5C5876)
    val LightAccent = Color(0xFF6350CC)      // Pip Iris (high WCAG contrast on cream/white)
    val LightAccentIndigo = Color(0xFF0284C7)

    // Semantic Status Tokens (friendly cozy vibrancy)
    val Emerald = Color(0xFF10B981)          // Ready / Active / Saved
    val Violet = Color(0xFFA78BFA)           // Autonomous Agent / NPU
    val Sky = Color(0xFF38BDF8)              // Cloud / Sky Blue
    val Amber = Color(0xFFF59E0B)            // Guidance / Confirmation
    val Rose = Color(0xFFFB7185)             // Stop / Cancel / Alert

    // Cozy Pip-Night Floating Pill (velvet plum over any app)
    val PillBackground = Color(0xF2222136)
    val PillSurface = Color(0xFF37364F)
    val PillBorder = Color(0x3DC6B9FF)
    val PipIrisButton = Color(0xFF6350CC)
}
