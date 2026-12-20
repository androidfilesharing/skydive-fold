package com.skydive.fold.core.config

import android.content.Context
import android.content.SharedPreferences
import com.skydive.fold.core.live.GeminiLiveVoices
import com.skydive.fold.core.llm.LlmProviderKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class AgentMode(val label: String) {
    ACTION("Action"),
    GUIDANCE("Guidance")
}

enum class ThemePreference(val label: String) {
    DARK("Obsidian Dark"),
    LIGHT("Cloud Light"),
    SYSTEM("Follow system")
}

/**
 * Provider-agnostic configuration for Skydive Fold.
 * Confirmation and privacy redaction are independent toggles.
 */
data class AgentConfig(
    val provider: LlmProviderKind = LlmProviderKind.GEMINI,
    val geminiApiKey: String = "",
    val customGeminiModel: String = "",
    val openaiApiKey: String = "",
    val openaiBaseUrl: String = LlmProviderKind.OPENAI_COMPATIBLE.defaultBaseUrl,
    val openaiModel: String = LlmProviderKind.OPENAI_COMPATIBLE.defaultModel,
    val anthropicApiKey: String = "",
    val anthropicBaseUrl: String = LlmProviderKind.ANTHROPIC.defaultBaseUrl,
    val anthropicModel: String = LlmProviderKind.ANTHROPIC.defaultModel,
    val enableFastPath: Boolean = true,
    val enableLiveWebRtc: Boolean = true,
    val geminiLiveVoice: String = "Aoede",
    val defaultMode: AgentMode = AgentMode.ACTION,
    val confirmSensitiveActions: Boolean = true,
    val confirmCountdownSeconds: Int = 0,
    val speechLanguage: String = "en-US",
    val speakReplies: Boolean = false,
    val themePreference: ThemePreference = ThemePreference.DARK,
    val enablePrivacyRedaction: Boolean = true,
    val enableGlidingCursor: Boolean = true,
    val enableWakeWord: Boolean = true,
    val autoShareScreenOnWakeWord: Boolean = true,
    val autoDuckMediaDuringLive: Boolean = true,
    val enableShizukuBackend: Boolean = false,
    val enableMediaProjectionVision: Boolean = true,
    val enableWindowOnlyScreenshot: Boolean = true,
    val extraSensitivePackages: String = "",
    val localGgufModelPath: String = "",
    val localGgufFileName: String = "",
    val localGgufSizeBytes: Long = 0L,
    val localGgufSourceUri: String = "",
    val localMmprojPath: String = "",
    val localMmprojFileName: String = "",
    val localContextSize: Int = 4096,
    val localThreads: Int = 4,
    val localMaxTokens: Int = 384,
    val localTemperature: Float = 0.2f,
    val localGpuLayers: Int = 0,
    val localInferenceCustomized: Boolean = false
) {
    val extraSensitivePackageSet: Set<String>
        get() = extraSensitivePackages.split(',', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSet()

    val hasGeminiLiveReady: Boolean
        get() = provider == LlmProviderKind.GEMINI && geminiApiKey.trim().isNotBlank()

    val hasCloudCredentials: Boolean
        get() = activeApiKey.isNotBlank()

    val hasLocalGgufReady: Boolean
        get() = provider == LlmProviderKind.ON_DEVICE_GGUF && localGgufModelPath.isNotBlank()

    val hasInferenceReady: Boolean
        get() = if (provider == LlmProviderKind.ON_DEVICE_GGUF) hasLocalGgufReady else hasCloudCredentials

    val activeApiKey: String
        get() = when (provider) {
            LlmProviderKind.GEMINI -> geminiApiKey.trim()
            LlmProviderKind.OPENAI_COMPATIBLE -> openaiApiKey.trim()
            LlmProviderKind.ANTHROPIC -> anthropicApiKey.trim()
            LlmProviderKind.ON_DEVICE_GGUF -> ""
        }

    val activeBaseUrl: String
        get() = when (provider) {
            LlmProviderKind.GEMINI -> GEMINI_BASE_URL
            LlmProviderKind.OPENAI_COMPATIBLE -> openaiBaseUrl.trim().ifBlank { LlmProviderKind.OPENAI_COMPATIBLE.defaultBaseUrl }
            LlmProviderKind.ANTHROPIC -> anthropicBaseUrl.trim().ifBlank { LlmProviderKind.ANTHROPIC.defaultBaseUrl }
            LlmProviderKind.ON_DEVICE_GGUF -> ""
        }

    val activeClassicModelId: String
        get() = when (provider) {
            LlmProviderKind.GEMINI -> {
                val custom = customGeminiModel.trim()
                if (custom.isEmpty() || looksLikeApiKey(custom) || isRetiredGeminiModel(custom)) {
                    DEFAULT_CLASSIC_MODEL
                } else {
                    custom
                }
            }
            LlmProviderKind.OPENAI_COMPATIBLE -> openaiModel.trim().ifBlank { LlmProviderKind.OPENAI_COMPATIBLE.defaultModel }
            LlmProviderKind.ANTHROPIC -> anthropicModel.trim().ifBlank { LlmProviderKind.ANTHROPIC.defaultModel }
            LlmProviderKind.ON_DEVICE_GGUF -> localGgufFileName.ifBlank { LlmProviderKind.ON_DEVICE_GGUF.defaultModel }
        }

    val customModelLooksLikeKey: Boolean
        get() = looksLikeApiKey(
            when (provider) {
                LlmProviderKind.GEMINI -> customGeminiModel.trim()
                LlmProviderKind.OPENAI_COMPATIBLE -> openaiModel.trim()
                LlmProviderKind.ANTHROPIC -> anthropicModel.trim()
                LlmProviderKind.ON_DEVICE_GGUF -> ""
            }
        )

    companion object {
        const val GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        const val DEFAULT_CLASSIC_MODEL = "gemini-3.5-flash-lite"
    }
}

class AgentConfigStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("skydive_fold_config", Context.MODE_PRIVATE)
    private val ioScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    private val cipherCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    @Volatile
    private var hadTransientDecryptFailure = false

    private val _config = MutableStateFlow(load())
    val config: StateFlow<AgentConfig> = _config.asStateFlow()

    fun update(transform: (AgentConfig) -> AgentConfig) {
        val updated = synchronized(this) {
            val next = transform(_config.value)
            _config.value = next
            next
        }
        ioScope.launch { save(updated) }
    }

    private fun encryptCached(prefKey: String, plaintext: String, existingRaw: String): String {
        if (plaintext.isBlank()) {
            if (hadTransientDecryptFailure && KeystoreSecretBox.isEncrypted(existingRaw)) {
                return existingRaw
            }
            cipherCache.remove(prefKey)
            return ""
        }
        val cached = cipherCache[prefKey]
        if (cached != null && cached.first == plaintext) return cached.second
        val enc = KeystoreSecretBox.encrypt(plaintext)
        if (enc.isBlank() || !KeystoreSecretBox.isEncrypted(enc)) {
            // Fail closed: never persist plaintext API keys.
            return if (KeystoreSecretBox.isEncrypted(existingRaw)) existingRaw else ""
        }
        cipherCache[prefKey] = plaintext to enc
        return enc
    }

    private fun decryptKey(prefKey: String): Pair<String, String> {
        val raw = prefs.getString(prefKey, "") ?: ""
        val dec = KeystoreSecretBox.decryptOrNull(raw)
        if (dec == null) hadTransientDecryptFailure = true
        val loaded = dec.orEmpty().also {
            if (it.isNotBlank() && KeystoreSecretBox.isEncrypted(raw)) {
                cipherCache[prefKey] = it to raw
            }
        }
        return raw to loaded
    }

    private fun load(): AgentConfig {
        val mode = runCatching {
            AgentMode.valueOf(prefs.getString("default_mode", AgentMode.ACTION.name)!!)
        }.getOrDefault(AgentMode.ACTION)

        val theme = runCatching {
            ThemePreference.valueOf(prefs.getString("theme_pref", ThemePreference.DARK.name)!!)
        }.getOrDefault(ThemePreference.DARK)

        val provider = runCatching {
            LlmProviderKind.valueOf(prefs.getString("llm_provider", LlmProviderKind.GEMINI.name)!!)
        }.getOrDefault(LlmProviderKind.GEMINI)

        hadTransientDecryptFailure = false
        val (rawGeminiKey, loadedGeminiKeyStart) = decryptKey("gemini_key")
        val (_, loadedOpenAi) = decryptKey("openai_key")
        val (_, loadedAnthropic) = decryptKey("anthropic_key")
        var loadedGeminiKey = loadedGeminiKeyStart

        var loadedCustomModel = prefs.getString("custom_model_GEMINI", "")
            ?.ifBlank { prefs.getString("custom_model", "") ?: "" }
            .orEmpty()

        var autoHealed = !hadTransientDecryptFailure &&
            rawGeminiKey.isNotBlank() && !KeystoreSecretBox.isEncrypted(rawGeminiKey)

        if (looksLikeApiKey(loadedCustomModel) && loadedGeminiKey.isBlank()) {
            loadedGeminiKey = loadedCustomModel.trim()
            loadedCustomModel = ""
            autoHealed = true
        }
        if (isRetiredGeminiModel(loadedCustomModel)) {
            loadedCustomModel = ""
            autoHealed = true
        }

        val wakeMigrated = prefs.getBoolean("halo_sky_v4_enabled_once", false)
        val loadedWakeWord = if (!wakeMigrated) {
            prefs.edit().putBoolean("halo_sky_v4_enabled_once", true).apply()
            autoHealed = true
            true
        } else {
            prefs.getBoolean("enable_wake_word", true)
        }

        val configObj = AgentConfig(
            provider = provider,
            geminiApiKey = loadedGeminiKey,
            customGeminiModel = loadedCustomModel,
            openaiApiKey = loadedOpenAi,
            openaiBaseUrl = prefs.getString("openai_base_url", LlmProviderKind.OPENAI_COMPATIBLE.defaultBaseUrl)
                ?: LlmProviderKind.OPENAI_COMPATIBLE.defaultBaseUrl,
            openaiModel = prefs.getString("openai_model", LlmProviderKind.OPENAI_COMPATIBLE.defaultModel)
                ?: LlmProviderKind.OPENAI_COMPATIBLE.defaultModel,
            anthropicApiKey = loadedAnthropic,
            anthropicBaseUrl = prefs.getString("anthropic_base_url", LlmProviderKind.ANTHROPIC.defaultBaseUrl)
                ?: LlmProviderKind.ANTHROPIC.defaultBaseUrl,
            anthropicModel = prefs.getString("anthropic_model", LlmProviderKind.ANTHROPIC.defaultModel)
                ?: LlmProviderKind.ANTHROPIC.defaultModel,
            enableFastPath = prefs.getBoolean("enable_fast_path", true),
            enableLiveWebRtc = prefs.getBoolean("enable_live_webrtc", true),
            geminiLiveVoice = GeminiLiveVoices.idForStored(prefs.getString("gemini_live_voice", "Aoede") ?: "Aoede"),
            defaultMode = mode,
            confirmSensitiveActions = prefs.getBoolean("confirm_sensitive", true),
            confirmCountdownSeconds = 0,
            speechLanguage = prefs.getString("speech_lang", "en-US") ?: "en-US",
            speakReplies = prefs.getBoolean("speak_replies", false),
            themePreference = theme,
            enablePrivacyRedaction = prefs.getBoolean("enable_privacy_redaction", true),
            enableGlidingCursor = prefs.getBoolean("enable_gliding_cursor", true),
            enableWakeWord = loadedWakeWord,
            autoShareScreenOnWakeWord = prefs.getBoolean("auto_share_screen_on_wake_word", true),
            autoDuckMediaDuringLive = prefs.getBoolean("auto_volume_dip_live_v3", true),
            enableShizukuBackend = prefs.getBoolean("enable_shizuku_backend", false),
            enableMediaProjectionVision = prefs.getBoolean("enable_media_projection_vision", true),
            enableWindowOnlyScreenshot = prefs.getBoolean("enable_window_only_screenshot", true),
            extraSensitivePackages = prefs.getString("extra_sensitive_packages", "") ?: "",
            localGgufModelPath = prefs.getString("local_gguf_path", "") ?: "",
            localGgufFileName = prefs.getString("local_gguf_name", "") ?: "",
            localGgufSizeBytes = prefs.getLong("local_gguf_size", 0L),
            localGgufSourceUri = prefs.getString("local_gguf_uri", "") ?: "",
            localMmprojPath = prefs.getString("local_mmproj_path", "") ?: "",
            localMmprojFileName = prefs.getString("local_mmproj_name", "") ?: "",
            localContextSize = prefs.getInt("local_ctx", 4096),
            localThreads = prefs.getInt("local_threads", 4),
            localMaxTokens = prefs.getInt("local_max_tokens", 384),
            localTemperature = prefs.getFloat("local_temp", 0.2f),
            localGpuLayers = prefs.getInt("local_gpu_layers", 0),
            localInferenceCustomized = prefs.getBoolean("local_inference_customized", false)
        )
        if (autoHealed) save(configObj)
        return configObj
    }

    private fun save(c: AgentConfig) {
        prefs.edit()
            .putInt("prefs_version", 9)
            .putString("llm_provider", c.provider.name)
            .putString("gemini_key", encryptCached("gemini_key", c.geminiApiKey, prefs.getString("gemini_key", "") ?: ""))
            .putString("openai_key", encryptCached("openai_key", c.openaiApiKey, prefs.getString("openai_key", "") ?: ""))
            .putString("anthropic_key", encryptCached("anthropic_key", c.anthropicApiKey, prefs.getString("anthropic_key", "") ?: ""))
            .putString("custom_model_GEMINI", c.customGeminiModel)
            .putString("openai_base_url", c.openaiBaseUrl)
            .putString("openai_model", c.openaiModel)
            .putString("anthropic_base_url", c.anthropicBaseUrl)
            .putString("anthropic_model", c.anthropicModel)
            .putBoolean("enable_fast_path", c.enableFastPath)
            .putBoolean("enable_live_webrtc", c.enableLiveWebRtc)
            .putString("gemini_live_voice", c.geminiLiveVoice)
            .putString("default_mode", c.defaultMode.name)
            .putBoolean("confirm_sensitive", c.confirmSensitiveActions)
            .putInt("confirm_countdown", 0)
            .putString("speech_lang", c.speechLanguage)
            .putBoolean("speak_replies", c.speakReplies)
            .putString("theme_pref", c.themePreference.name)
            .putBoolean("enable_privacy_redaction", c.enablePrivacyRedaction)
            .putBoolean("enable_gliding_cursor", c.enableGlidingCursor)
            .putBoolean("enable_wake_word", c.enableWakeWord)
            .putBoolean("auto_share_screen_on_wake_word", c.autoShareScreenOnWakeWord)
            .putBoolean("auto_volume_dip_live_v3", c.autoDuckMediaDuringLive)
            .putBoolean("enable_shizuku_backend", c.enableShizukuBackend)
            .putBoolean("enable_media_projection_vision", c.enableMediaProjectionVision)
            .putBoolean("enable_window_only_screenshot", c.enableWindowOnlyScreenshot)
            .putString("extra_sensitive_packages", c.extraSensitivePackages)
            .putString("local_gguf_path", c.localGgufModelPath)
            .putString("local_gguf_name", c.localGgufFileName)
            .putLong("local_gguf_size", c.localGgufSizeBytes)
            .putString("local_gguf_uri", c.localGgufSourceUri)
            .putString("local_mmproj_path", c.localMmprojPath)
            .putString("local_mmproj_name", c.localMmprojFileName)
            .putInt("local_ctx", c.localContextSize)
            .putInt("local_threads", c.localThreads)
            .putInt("local_max_tokens", c.localMaxTokens)
            .putFloat("local_temp", c.localTemperature)
            .putInt("local_gpu_layers", c.localGpuLayers)
            .putBoolean("local_inference_customized", c.localInferenceCustomized)
            .apply()
    }
}

fun isRetiredGeminiModel(model: String): Boolean {
    val clean = model.trim().removePrefix("models/").lowercase()
    return clean == "gemini-2.5-flash" ||
        clean == "gemini-2.5-flash-lite" ||
        clean == "gemini-2.0-flash" ||
        clean == "gemini-2.0-flash-exp"
}

/**
 * Guards against accidentally pasting an API key into the Model ID field.
 */
fun looksLikeApiKey(value: String): Boolean {
    if (value.isBlank()) return false
    if (value.startsWith("sk-") || value.startsWith("AIza") || value.startsWith("gsk_")) return true
    if (Regex("^[0-9a-fA-F]{24,}\\.[A-Za-z0-9_-]{8,}$").matches(value)) return true
    return value.length >= 42 && !value.contains('/')
}
