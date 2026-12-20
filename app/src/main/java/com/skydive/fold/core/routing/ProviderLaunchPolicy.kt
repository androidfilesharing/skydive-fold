package com.skydive.fold.core.routing

import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.llm.LlmProviderKind

enum class SummonRoute {
    GEMINI_LIVE,
    COMMAND_INPUT,
    BLOCKED_GEMINI_KEY,
    BLOCKED_PROVIDER_KEY,
    BLOCKED_GGUF_MODEL
}

/**
 * Decides how Orb, wake word, assistant, and Quick Settings summons should start.
 * Gemini Live is the only path that needs a Gemini API key.
 */
object ProviderLaunchPolicy {
    fun requiresGeminiApiKey(config: AgentConfig): Boolean {
        return config.provider == LlmProviderKind.GEMINI
    }

    fun routeForSummon(config: AgentConfig): SummonRoute {
        return when (config.provider) {
            LlmProviderKind.GEMINI -> {
                if (config.geminiApiKey.trim().isBlank()) SummonRoute.BLOCKED_GEMINI_KEY
                else SummonRoute.GEMINI_LIVE
            }
            LlmProviderKind.ON_DEVICE_GGUF -> {
                if (config.localGgufModelPath.isBlank()) SummonRoute.BLOCKED_GGUF_MODEL
                else SummonRoute.COMMAND_INPUT
            }
            LlmProviderKind.OPENAI_COMPATIBLE,
            LlmProviderKind.ANTHROPIC -> {
                if (config.activeApiKey.isBlank()) SummonRoute.BLOCKED_PROVIDER_KEY
                else SummonRoute.COMMAND_INPUT
            }
        }
    }

    fun blockedMessage(route: SummonRoute, config: AgentConfig): String {
        return when (route) {
            SummonRoute.BLOCKED_GEMINI_KEY -> "Add a Gemini API key in Settings to start Live."
            SummonRoute.BLOCKED_PROVIDER_KEY -> "Add an API key for ${config.provider.label} in Settings."
            SummonRoute.BLOCKED_GGUF_MODEL -> "Select or download a .gguf model in Settings. No API key is required."
            else -> ""
        }
    }

    fun readinessStatus(config: AgentConfig): String {
        return when (config.provider) {
            LlmProviderKind.ON_DEVICE_GGUF -> {
                val model = config.localGgufFileName.ifBlank { "no model selected" }
                if (config.hasLocalGgufReady) "Ready · On-Device GGUF ($model)"
                else "Select a GGUF model in Settings"
            }
            LlmProviderKind.OPENAI_COMPATIBLE -> {
                if (config.hasInferenceReady) "Ready · OpenAI-compatible"
                else "Add an OpenAI-compatible API key in Settings"
            }
            LlmProviderKind.ANTHROPIC -> {
                if (config.hasInferenceReady) "Ready · Anthropic"
                else "Add an Anthropic API key in Settings"
            }
            LlmProviderKind.GEMINI -> {
                if (config.hasGeminiLiveReady) "Ready · Google Gemini"
                else "Add a Gemini API key in Settings"
            }
        }
    }

    fun setupHint(config: AgentConfig): String {
        return when (routeForSummon(config)) {
            SummonRoute.BLOCKED_GGUF_MODEL -> "Select or download a .gguf model in Settings to enable offline Skydive."
            SummonRoute.BLOCKED_PROVIDER_KEY -> "Add an API key for ${config.provider.label} in Settings to enable Skydive."
            SummonRoute.BLOCKED_GEMINI_KEY -> "Add a Gemini API key in Settings to enable Skydive."
            else -> ""
        }
    }

    fun orbHint(config: AgentConfig): String {
        return if (config.provider == LlmProviderKind.GEMINI) {
            "One Orb tap starts Live in any app"
        } else {
            "One Orb tap opens command input for ${config.provider.label}"
        }
    }
}
