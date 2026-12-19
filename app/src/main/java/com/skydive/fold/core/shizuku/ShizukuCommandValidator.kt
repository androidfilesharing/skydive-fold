package com.skydive.fold.core.shizuku

import java.net.URI
import java.util.Locale

/**
 * Strict named-operation validator for the optional Shizuku bridge.
 * Generic binary allowlists and arbitrary URI passthrough are rejected.
 */
object ShizukuCommandValidator {

    enum class NamedOperation {
        SET_BRIGHTNESS_MODE_MANUAL,
        SET_BRIGHTNESS_LEVEL,
        GET_BRIGHTNESS_LEVEL,
        SET_AUTO_ROTATE,
        SET_WIFI,
        SET_BLUETOOTH,
        SET_MOBILE_DATA,
        SET_AIRPLANE,
        SET_DND,
        SET_DARK_MODE,
        MEDIA_DISPATCH,
        LAUNCH_PACKAGE,
        LAUNCH_URI
    }

    data class ValidatedCommand(
        val operation: NamedOperation,
        val args: Array<String>
    )

    fun validateNamedOperation(operation: String, params: List<String>): ValidatedCommand? {
        val op = runCatching { NamedOperation.valueOf(operation.trim().uppercase(Locale.ROOT)) }.getOrNull()
            ?: return null
        return when (op) {
            NamedOperation.SET_BRIGHTNESS_MODE_MANUAL ->
                ValidatedCommand(op, arrayOf("settings", "put", "system", "screen_brightness_mode", "0"))
            NamedOperation.SET_BRIGHTNESS_LEVEL -> {
                val level = params.firstOrNull()?.toIntOrNull()?.coerceIn(4, 255) ?: return null
                ValidatedCommand(op, arrayOf("settings", "put", "system", "screen_brightness", level.toString()))
            }
            NamedOperation.GET_BRIGHTNESS_LEVEL ->
                ValidatedCommand(op, arrayOf("settings", "get", "system", "screen_brightness"))
            NamedOperation.SET_AUTO_ROTATE -> {
                val enabled = parseBool(params.firstOrNull()) ?: return null
                ValidatedCommand(op, arrayOf("settings", "put", "system", "accelerometer_rotation", if (enabled) "1" else "0"))
            }
            NamedOperation.SET_WIFI -> {
                val enabled = parseBool(params.firstOrNull()) ?: return null
                ValidatedCommand(op, arrayOf("cmd", "wifi", "set-wifi-enabled", if (enabled) "enabled" else "disabled"))
            }
            NamedOperation.SET_BLUETOOTH -> {
                val enabled = parseBool(params.firstOrNull()) ?: return null
                ValidatedCommand(op, arrayOf("cmd", "bluetooth_manager", if (enabled) "enable" else "disable"))
            }
            NamedOperation.SET_MOBILE_DATA -> {
                val enabled = parseBool(params.firstOrNull()) ?: return null
                ValidatedCommand(op, arrayOf("svc", "data", if (enabled) "enable" else "disable"))
            }
            NamedOperation.SET_AIRPLANE -> {
                val enabled = parseBool(params.firstOrNull()) ?: return null
                ValidatedCommand(op, arrayOf("cmd", "connectivity", "airplane-mode", if (enabled) "enable" else "disable"))
            }
            NamedOperation.SET_DND -> {
                val enabled = parseBool(params.firstOrNull()) ?: return null
                ValidatedCommand(op, arrayOf("cmd", "notification", "set_dnd", if (enabled) "on" else "off"))
            }
            NamedOperation.SET_DARK_MODE -> {
                val enabled = parseBool(params.firstOrNull()) ?: return null
                ValidatedCommand(op, arrayOf("cmd", "uimode", "night", if (enabled) "yes" else "no"))
            }
            NamedOperation.MEDIA_DISPATCH -> {
                val action = params.firstOrNull()?.lowercase(Locale.ROOT) ?: return null
                if (action !in setOf("play-pause", "next", "previous", "play", "pause", "stop")) return null
                ValidatedCommand(op, arrayOf("cmd", "media_session", "dispatch", action))
            }
            NamedOperation.LAUNCH_PACKAGE -> {
                val pkg = params.firstOrNull()?.trim().orEmpty()
                if (!PACKAGE_REGEX.matches(pkg)) return null
                ValidatedCommand(
                    op,
                    arrayOf(
                        "am", "start",
                        "-a", "android.intent.action.MAIN",
                        "-c", "android.intent.category.LAUNCHER",
                        "-p", pkg
                    )
                )
            }
            NamedOperation.LAUNCH_URI -> {
                val uri = params.firstOrNull()?.trim().orEmpty()
                if (!isSafeLaunchUri(uri)) return null
                val pkg = params.getOrNull(1)?.trim().orEmpty()
                val args = mutableListOf("am", "start", "-a", "android.intent.action.VIEW", "-d", uri)
                if (pkg.isNotBlank()) {
                    if (!PACKAGE_REGEX.matches(pkg)) return null
                    args += listOf("-p", pkg)
                }
                ValidatedCommand(op, args.toTypedArray())
            }
        }
    }

    fun isSafeLaunchUri(raw: String): Boolean {
        if (raw.isBlank() || raw.length > 2048) return false
        val lower = raw.lowercase(Locale.ROOT)
        if (BLOCKED_URI_PREFIXES.any { lower.startsWith(it) }) return false
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme !in ALLOWED_URI_SCHEMES) return false
        if (scheme == "http" || scheme == "https") {
            val host = uri.host ?: return false
            if (host.isBlank() || host.contains("..")) return false
        }
        return true
    }

    fun rejectGenericArgs(args: Array<String>?): Boolean {
        // Any generic argv execution is disallowed. Named operations are required.
        return true
    }

    private fun parseBool(raw: String?): Boolean? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "1", "true", "yes", "on", "enable", "enabled" -> true
        "0", "false", "no", "off", "disable", "disabled" -> false
        else -> null
    }

    private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    private val ALLOWED_URI_SCHEMES = setOf(
        "https", "http", "geo", "google.navigation", "market", "mailto", "tel", "sms", "smsto"
    )

    private val BLOCKED_URI_PREFIXES = listOf(
        "javascript:", "file:", "content:", "intent:", "android-app:", "data:", "blob:"
    )
}
