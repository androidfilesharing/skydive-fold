package com.skydive.fold.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.ThemePreference
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Immutable
data class SkydiveExtendedColors(
    val border: Color,
    val surfaceElevated: Color,
    val textSecondary: Color,
    val accentIndigo: Color,
    val isDark: Boolean
)

val LocalSkydiveColors = staticCompositionLocalOf {
    SkydiveExtendedColors(
        border = SkydiveColors.DarkBorder,
        surfaceElevated = SkydiveColors.DarkSurfaceElevated,
        textSecondary = SkydiveColors.DarkTextSecondary,
        accentIndigo = SkydiveColors.DarkAccentIndigo,
        isDark = true
    )
}

private val DarkScheme = darkColorScheme(
    primary = SkydiveColors.DarkAccent,
    onPrimary = Color(0xFF04131A),
    secondary = SkydiveColors.DarkAccentIndigo,
    onSecondary = Color.White,
    background = SkydiveColors.DarkBg,
    onBackground = SkydiveColors.DarkTextPrimary,
    surface = SkydiveColors.DarkSurface,
    onSurface = SkydiveColors.DarkTextPrimary,
    surfaceVariant = SkydiveColors.DarkSurfaceElevated,
    onSurfaceVariant = SkydiveColors.DarkTextSecondary,
    outline = SkydiveColors.DarkBorder,
    error = SkydiveColors.Rose,
    onError = Color.White
)

private val LightScheme = lightColorScheme(
    primary = SkydiveColors.LightAccent,
    onPrimary = Color.White,
    secondary = SkydiveColors.LightAccentIndigo,
    onSecondary = Color.White,
    background = SkydiveColors.LightBg,
    onBackground = SkydiveColors.LightTextPrimary,
    surface = SkydiveColors.LightSurface,
    onSurface = SkydiveColors.LightTextPrimary,
    surfaceVariant = SkydiveColors.LightSurfaceElevated,
    onSurfaceVariant = SkydiveColors.LightTextSecondary,
    outline = SkydiveColors.LightBorder,
    error = SkydiveColors.Rose,
    onError = Color.White
)

@Composable
fun SkydiveFoldTheme(
    overrideDarkTheme: Boolean? = null,
    content: @Composable () -> Unit
) {
    val themePreference by remember {
        SkydiveApp.instance.configStore.config
            .map { it.themePreference }
            .distinctUntilChanged()
    }.collectAsState(initial = SkydiveApp.instance.configStore.config.value.themePreference)
    val useDark = overrideDarkTheme ?: when (themePreference) {
        ThemePreference.DARK -> true
        ThemePreference.LIGHT -> false
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
    }

    val extended = if (useDark) {
        SkydiveExtendedColors(
            border = SkydiveColors.DarkBorder,
            surfaceElevated = SkydiveColors.DarkSurfaceElevated,
            textSecondary = SkydiveColors.DarkTextSecondary,
            accentIndigo = SkydiveColors.DarkAccentIndigo,
            isDark = true
        )
    } else {
        SkydiveExtendedColors(
            border = SkydiveColors.LightBorder,
            surfaceElevated = SkydiveColors.LightSurfaceElevated,
            textSecondary = SkydiveColors.LightTextSecondary,
            accentIndigo = SkydiveColors.LightAccentIndigo,
            isDark = false
        )
    }

    CompositionLocalProvider(LocalSkydiveColors provides extended) {
        MaterialTheme(
            colorScheme = if (useDark) DarkScheme else LightScheme,
            typography = SkydiveTypography,
            content = content
        )
    }
}
