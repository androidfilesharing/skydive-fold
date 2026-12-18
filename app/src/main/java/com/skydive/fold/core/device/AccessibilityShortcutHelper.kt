package com.skydive.fold.core.device

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.quicksettings.TileService
import com.skydive.fold.service.SkydiveAccessibilityService
import com.skydive.fold.service.SkydiveBankingTileService
import com.skydive.fold.service.SkydiveTileService

/**
 * Official, 100% Android-compliant shortcut helpers for fast m-Banking toggle & re-enable:
 * - Builds deep-link Accessibility Settings Intent targeting SkydiveAccessibilityService directly.
 * - Detects whether the user has configured Android / Samsung One UI 8's native Accessibility
 *   Hardware Shortcut (e.g., Side Key + Volume Up -> 0.5s instant ON/OFF without opening Settings!).
 * - Keeps Quick Settings Tiles synchronized whenever Accessibility connects or disconnects.
 */
object AccessibilityShortcutHelper {

    const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    fun serviceComponentString(packageName: String): String =
        "$packageName/${SkydiveAccessibilityService::class.java.name}"

    fun buildDirectAccessibilityIntent(context: Context): Intent {
        val component = serviceComponentString(context.packageName)
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            putExtra(EXTRA_FRAGMENT_ARG_KEY, component)
            putExtra(
                EXTRA_SHOW_FRAGMENT_ARGS,
                Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, component) }
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    /**
     * Checks whether Skydive is already bound to Android's native Accessibility Hardware Shortcut
     * or Accessibility Button (read-only Settings.Secure query).
     */
    fun isNativeShortcutConfigured(context: Context): Boolean {
        val cr = context.contentResolver
        val shortcutTargets = runCatching {
            Settings.Secure.getString(cr, "accessibility_shortcut_target_service").orEmpty()
        }.getOrDefault("")
        val buttonTargets = runCatching {
            Settings.Secure.getString(cr, "accessibility_button_targets").orEmpty()
        }.getOrDefault("")
        // Samsung One UI 8 Side Key + Volume Up ("Direct Access") hardware shortcut key
        val samsungDirectTargets = runCatching {
            Settings.Secure.getString(cr, "accessibility_direct_access_target_service").orEmpty()
        }.getOrDefault("")
        return containsSkydiveTarget(context.packageName, shortcutTargets) ||
            containsSkydiveTarget(context.packageName, buttonTargets) ||
            containsSkydiveTarget(context.packageName, samsungDirectTargets)
    }

    internal fun containsSkydiveTarget(packageName: String, rawTargets: String): Boolean {
        if (rawTargets.isBlank()) return false
        val expected = serviceComponentString(packageName)
        val shortExpected = "$packageName/.service.SkydiveAccessibilityService"
        return rawTargets.split(':').any { token ->
            val clean = token.trim()
            clean.equals(expected, ignoreCase = true) ||
                clean.equals(shortExpected, ignoreCase = true) ||
                (clean.startsWith("$packageName/", ignoreCase = true) &&
                    clean.endsWith("SkydiveAccessibilityService", ignoreCase = true))
        }
    }

    fun requestTilesRefresh(context: Context) {
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, SkydiveTileService::class.java)
            )
        }
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, SkydiveBankingTileService::class.java)
            )
        }
    }
}
