package com.skydive.fold.core.config

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class GlmEndpointMode(val label: String, val baseUrl: String) {
    ZAI_GLOBAL("Z.ai Global", "https://api.z.ai/api/paas/v4"),
    ZAI_CODING("Z.ai Coding", "https://api.z.ai/api/coding/paas/v4"),
    BIGMODEL_CN("BigModel CN", "https://open.bigmodel.cn/api/paas/v4")
}

enum class CloudProvider(val displayName: String, val defaultModel: String, val defaultBaseUrl: String) {
    CHATGPT_OAUTH(
        displayName = "ChatGPT Login",
        defaultModel = "gpt-6.2-sol",
        defaultBaseUrl = "https://api.openai.com/v1"
    ),
    GEMINI(
        displayName = "Google Gemini",
        defaultModel = "gemini-3.5-flash-lite",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta"
    ),
    ZAI_GLM(
        displayName = "Z.ai GLM-5.4",
        defaultModel = "glm-5.4",
        defaultBaseUrl = "https://api.z.ai/api/paas/v4"
    ),
    OPENAI(
        displayName = "OpenAI API",
        defaultModel = "gpt-6.1-terra",
        defaultBaseUrl = "https://api.openai.com/v1"
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        defaultModel = "openai/gpt-6.1-terra",
        defaultBaseUrl = "https://openrouter.ai/api/v1"
    )
}

enum class AgentMode(val label: String) {
    ACTION("Action"),
    GUIDANCE("Guidance")
}

enum class ThemePreference(val label: String) {
    DARK("Obsidian Dark"),
    LIGHT("Cloud Light"),
    SYSTEM("Ikuti Sistem")
}

enum class VisionAttachMode(val label: String) {
    SMART("Smart Hybrid"),
    ALWAYS("Selalu Visual"),
    TEXT_ONLY("Hemat (UI Tree)")
}

data class AgentConfig(
    val cloudProvider: CloudProvider = CloudProvider.GEMINI,
    val openAiApiKey: String = "",
    val geminiApiKey: String = "",
    val glmApiKey: String = "",
    val openRouterApiKey: String = "",
    val customModelId: String = "",
    val customModelsByProvider: Map<CloudProvider, String> = emptyMap(),
    val customBaseUrl: String = "",
    // Z.ai / BigModel GLM-5.4 options ("auto" uses fast "low" on normal steps, escalates to "high" if stuck)
    val glmEndpointMode: GlmEndpointMode = GlmEndpointMode.ZAI_CODING,
    val glmReasoningEffort: String = "auto",
    // Automatic cloud failover (e.g. Gemini <-> Z.ai GLM-5.4)
    val enableAutoFallback: Boolean = true,
    // Layer 0: Local deterministic fast-path (Rp 0, <0.3s)
    val enableFastPath: Boolean = true,
    // Layer 1: Optional Local NPU llama.cpp server (e.g., Sico-GUI-4B)
    val enableLocalNpu: Boolean = false,
    val localNpuBaseUrl: String = "http://127.0.0.1:8080/v1",
    val localNpuModel: String = "sico-gui-4b",
    // Layer 2: Cloud frontier reasoning + optional UI-TARS visual fallback
    val enableCloudBrain: Boolean = true,
    val enableUiTarsFallback: Boolean = false,
    val uiTarsModel: String = "bytedance/ui-tars-1.5-7b",
    // UX & Safety
    val defaultMode: AgentMode = AgentMode.ACTION,
    val visionAttachMode: VisionAttachMode = VisionAttachMode.ALWAYS,
    val confirmSensitiveActions: Boolean = true,
    val confirmCountdownSeconds: Int = 3,
    val maxStepsPerTask: Int = 30,
    val speechLanguage: String = "id-ID",
    val speakReplies: Boolean = false,
    val themePreference: ThemePreference = ThemePreference.DARK,
    // Skydive Fold 2.0 / 3.0 — Alive Voice Shell + Autonomous Frontier Brain + Shizuku
    val enableGeminiLive: Boolean = true,
    val geminiLiveVoice: String = "Aoede",
    val enablePrivacyRedaction: Boolean = true,
    val enableGlidingCursor: Boolean = true,
    val enableWakeWord: Boolean = false,
    val autoDuckMediaDuringLive: Boolean = true,
    val enableShizukuBackend: Boolean = true,
    val enableMediaProjectionVision: Boolean = true,
    val enableLiveAutonomousDelegation: Boolean = true,
    val preferGlmForAutonomousBrain: Boolean = true,
    // Skydive Fold 3.3 (Freedive / Pip Edition): ChatGPT OAuth, Window-Only Vision, Speculative Pre-Warm
    val chatGptOAuthSignedIn: Boolean = false,
    val chatGptOAuthModel: String = "gpt-6.2-sol",
    val preferChatGptForAutonomousBrain: Boolean = true,
    val enableWindowOnlyScreenshot: Boolean = true,
    val enableSpeculativePrewarm: Boolean = true
) {
    val hasGeminiLiveReady: Boolean
        get() = enableCloudBrain && enableGeminiLive && geminiApiKey.isNotBlank()

    fun hasCredentialsFor(provider: CloudProvider): Boolean = when (provider) {
        CloudProvider.CHATGPT_OAUTH -> chatGptOAuthSignedIn
        else -> apiKeyFor(provider).isNotBlank()
    }

    /**
     * Split-Brain Routing:
     * 1. If user signed into ChatGPT OAuth (`chatgpt.tokens.use.direct`) and `preferChatGptForAutonomousBrain` is ON,
     *    route multi-step Autonomous GUI execution, Gameplay Co-Pilot & System-2 Deep Brain to their ChatGPT account
     *    while Gemini Live stays dedicated to 24kHz duplex voice!
     * 2. Otherwise, if user has BOTH Gemini Key and Z.ai GLM-5.4 Key, route Autonomous Brain to GLM-5.4.
     */
    val effectiveAutonomousProvider: CloudProvider
        get() = when {
            cloudProvider == CloudProvider.CHATGPT_OAUTH && chatGptOAuthSignedIn ->
                CloudProvider.CHATGPT_OAUTH
            preferChatGptForAutonomousBrain &&
                cloudProvider == CloudProvider.GEMINI &&
                chatGptOAuthSignedIn ->
                CloudProvider.CHATGPT_OAUTH
            preferGlmForAutonomousBrain &&
                cloudProvider == CloudProvider.GEMINI &&
                glmApiKey.isNotBlank() ->
                CloudProvider.ZAI_GLM
            cloudProvider == CloudProvider.CHATGPT_OAUTH && !chatGptOAuthSignedIn ->
                secondaryFallbackProvider ?: CloudProvider.GEMINI
            else -> cloudProvider
        }

    fun apiKeyFor(provider: CloudProvider): String = when (provider) {
        CloudProvider.CHATGPT_OAUTH -> if (chatGptOAuthSignedIn) "CHATGPT_OAUTH_ACTIVE" else ""
        CloudProvider.OPENAI -> openAiApiKey.trim()
        CloudProvider.GEMINI -> geminiApiKey.trim()
        CloudProvider.ZAI_GLM -> glmApiKey.trim()
        CloudProvider.OPENROUTER -> openRouterApiKey.trim()
    }

    fun resolvedModelFor(provider: CloudProvider): String {
        if (provider == CloudProvider.CHATGPT_OAUTH) {
            val customOAuth = if (cloudProvider == CloudProvider.CHATGPT_OAUTH) {
                customModelId.trim().ifEmpty { customModelsByProvider[provider]?.trim().orEmpty() }
            } else {
                customModelsByProvider[provider]?.trim().orEmpty()
            }
            val candidate = customOAuth.ifEmpty { chatGptOAuthModel.trim() }
            return if (candidate.isEmpty() || looksLikeApiKey(candidate)) provider.defaultModel else candidate
        }
        val custom = if (provider == cloudProvider) {
            customModelId.trim().ifEmpty { customModelsByProvider[provider]?.trim().orEmpty() }
        } else {
            customModelsByProvider[provider]?.trim().orEmpty()
        }
        if (custom.isEmpty() || looksLikeApiKey(custom) || isRetiredGeminiModel(custom)) {
            return provider.defaultModel
        }
        return custom
    }

    fun baseUrlFor(provider: CloudProvider): String = when {
        provider == cloudProvider && customBaseUrl.trim().isNotEmpty() -> customBaseUrl.trim()
        provider == CloudProvider.ZAI_GLM -> glmBaseUrl
        else -> provider.defaultBaseUrl
    }

    val activeApiKey: String
        get() = apiKeyFor(cloudProvider)

    val activeModelId: String
        get() = resolvedModelFor(cloudProvider)

    val customModelLooksLikeKey: Boolean
        get() = looksLikeApiKey(customModelId.trim())

    val glmBaseUrl: String
        get() = glmEndpointMode.baseUrl

    val activeBaseUrl: String
        get() = customBaseUrl.trim().ifEmpty {
            if (cloudProvider == CloudProvider.ZAI_GLM) glmBaseUrl else cloudProvider.defaultBaseUrl
        }

    val hasCloudCredentials: Boolean
        get() = hasCredentialsFor(cloudProvider) ||
            chatGptOAuthSignedIn ||
            (enableAutoFallback && secondaryFallbackProvider != null)

    val secondaryFallbackProvider: CloudProvider?
        get() {
            if (!enableAutoFallback) return null
            val candidates = listOf(
                CloudProvider.CHATGPT_OAUTH,
                CloudProvider.ZAI_GLM,
                CloudProvider.GEMINI,
                CloudProvider.OPENAI,
                CloudProvider.OPENROUTER
            ).filter { it != cloudProvider }
            return candidates.firstOrNull { hasCredentialsFor(it) }
        }
}

class AgentConfigStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("skydive_fold_config", Context.MODE_PRIVATE)
    private val ioScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    // Cache encrypted ciphertext per key so editing one setting NEVER triggers 4x hardware Keystore Binder IPC!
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
            // Anti-wipe: if Keystore transiently failed to decrypt at boot and user didn't explicitly edit this key, preserve ciphertext!
            if (hadTransientDecryptFailure && KeystoreSecretBox.isEncrypted(existingRaw)) {
                return existingRaw
            }
            cipherCache.remove(prefKey)
            return ""
        }
        val cached = cipherCache[prefKey]
        if (cached != null && cached.first == plaintext) return cached.second
        val enc = KeystoreSecretBox.encrypt(plaintext)
        cipherCache[prefKey] = plaintext to enc
        return enc
    }

    private fun load(): AgentConfig {
        val provider = runCatching {
            CloudProvider.valueOf(prefs.getString("cloud_provider", CloudProvider.GEMINI.name)!!)
        }.getOrDefault(CloudProvider.GEMINI)

        val mode = runCatching {
            AgentMode.valueOf(prefs.getString("default_mode", AgentMode.ACTION.name)!!)
        }.getOrDefault(AgentMode.ACTION)

        val theme = runCatching {
            ThemePreference.valueOf(prefs.getString("theme_pref", ThemePreference.DARK.name)!!)
        }.getOrDefault(ThemePreference.DARK)

        val vision = runCatching {
            VisionAttachMode.valueOf(prefs.getString("vision_mode", VisionAttachMode.ALWAYS.name)!!)
        }.getOrDefault(VisionAttachMode.ALWAYS)

        val perProviderModels = CloudProvider.entries.associateWith { p ->
            prefs.getString("custom_model_${p.name}", "") ?: ""
        }.toMutableMap()
        val legacyCustomModel = prefs.getString("custom_model", "") ?: ""
        var loadedCustomModel = perProviderModels[provider].orEmpty().ifBlank { legacyCustomModel }

        val rawGlmKey = prefs.getString("glm_key", "") ?: ""
        val rawOpenAiKey = prefs.getString("openai_key", "") ?: ""
        val rawGeminiKey = prefs.getString("gemini_key", "") ?: ""
        val rawOpenRouterKey = prefs.getString("openrouter_key", "") ?: ""

        val decGlm = KeystoreSecretBox.decryptOrNull(rawGlmKey)
        val decOpenAi = KeystoreSecretBox.decryptOrNull(rawOpenAiKey)
        val decGemini = KeystoreSecretBox.decryptOrNull(rawGeminiKey)
        val decOpenRouter = KeystoreSecretBox.decryptOrNull(rawOpenRouterKey)
        hadTransientDecryptFailure = (decGlm == null || decOpenAi == null || decGemini == null || decOpenRouter == null)

        var loadedGlmKey = decGlm.orEmpty().also { if (it.isNotBlank() && KeystoreSecretBox.isEncrypted(rawGlmKey)) cipherCache["glm_key"] = it to rawGlmKey }
        var loadedOpenAiKey = decOpenAi.orEmpty().also { if (it.isNotBlank() && KeystoreSecretBox.isEncrypted(rawOpenAiKey)) cipherCache["openai_key"] = it to rawOpenAiKey }
        var loadedGeminiKey = decGemini.orEmpty().also { if (it.isNotBlank() && KeystoreSecretBox.isEncrypted(rawGeminiKey)) cipherCache["gemini_key"] = it to rawGeminiKey }
        var loadedOpenRouterKey = decOpenRouter.orEmpty().also { if (it.isNotBlank() && KeystoreSecretBox.isEncrypted(rawOpenRouterKey)) cipherCache["openrouter_key"] = it to rawOpenRouterKey }

        // Automatically migrate any legacy plaintext API keys to hardware Keystore AES-256-GCM (ONLY if decrypt succeeded!)
        var autoHealed = !hadTransientDecryptFailure && listOf(rawGlmKey, rawOpenAiKey, rawGeminiKey, rawOpenRouterKey)
            .any { it.isNotBlank() && !KeystoreSecretBox.isEncrypted(it) }
        if (looksLikeApiKey(loadedCustomModel)) {
            when {
                provider == CloudProvider.ZAI_GLM && loadedGlmKey.isBlank() -> {
                    loadedGlmKey = loadedCustomModel.trim()
                    loadedCustomModel = ""
                    autoHealed = true
                }
                provider == CloudProvider.GEMINI && loadedGeminiKey.isBlank() -> {
                    loadedGeminiKey = loadedCustomModel.trim()
                    loadedCustomModel = ""
                    autoHealed = true
                }
                provider == CloudProvider.OPENAI && loadedOpenAiKey.isBlank() -> {
                    loadedOpenAiKey = loadedCustomModel.trim()
                    loadedCustomModel = ""
                    autoHealed = true
                }
                provider == CloudProvider.OPENROUTER && loadedOpenRouterKey.isBlank() -> {
                    loadedOpenRouterKey = loadedCustomModel.trim()
                    loadedCustomModel = ""
                    autoHealed = true
                }
            }
        }

        val glmEndpoint = runCatching {
            val savedMode = prefs.getString("glm_endpoint_mode", null)
            if (savedMode != null) {
                GlmEndpointMode.valueOf(savedMode)
            } else if (prefs.getBoolean("glm_china_endpoint", false)) {
                GlmEndpointMode.BIGMODEL_CN
            } else {
                GlmEndpointMode.ZAI_CODING
            }
        }.getOrDefault(GlmEndpointMode.ZAI_CODING)

        val prefsVersion = prefs.getInt("prefs_version", 1)
        var loadedGlmEffort = prefs.getString("glm_reasoning_effort", "auto") ?: "auto"
        var loadedLocalNpu = prefs.getBoolean("enable_local_npu", false)
        var loadedMaxSteps = prefs.getInt("max_steps", 30)
        if (prefsVersion < 2) {
            if (loadedGlmEffort == "max") loadedGlmEffort = "auto"
            autoHealed = true
        }
        if (prefsVersion < 4 && loadedMaxSteps <= 18) {
            loadedMaxSteps = 30
            autoHealed = true
        }
        if (prefsVersion < 5) {
            // Auto-migrate retired Gemini 2.5 Flash models (HTTP 404 for new accounts) -> default gemini-3.5-flash-lite
            val savedGeminiModel = perProviderModels[CloudProvider.GEMINI].orEmpty()
            if (isRetiredGeminiModel(savedGeminiModel)) {
                perProviderModels[CloudProvider.GEMINI] = ""
                if (provider == CloudProvider.GEMINI) loadedCustomModel = ""
                autoHealed = true
            }
            if (provider == CloudProvider.GEMINI && isRetiredGeminiModel(loadedCustomModel)) {
                loadedCustomModel = ""
                autoHealed = true
            }
        }

        perProviderModels[provider] = loadedCustomModel

        val configObj = AgentConfig(
            cloudProvider = provider,
            openAiApiKey = loadedOpenAiKey,
            geminiApiKey = loadedGeminiKey,
            glmApiKey = loadedGlmKey,
            openRouterApiKey = loadedOpenRouterKey,
            customModelId = loadedCustomModel,
            customModelsByProvider = perProviderModels,
            customBaseUrl = prefs.getString("custom_base_url", "") ?: "",
            glmEndpointMode = glmEndpoint,
            glmReasoningEffort = loadedGlmEffort,
            enableAutoFallback = prefs.getBoolean("enable_auto_fallback", true),
            enableFastPath = prefs.getBoolean("enable_fast_path", true),
            enableLocalNpu = loadedLocalNpu,
            localNpuBaseUrl = prefs.getString("local_npu_url", "http://127.0.0.1:8080/v1")
                ?: "http://127.0.0.1:8080/v1",
            localNpuModel = prefs.getString("local_npu_model", "sico-gui-4b") ?: "sico-gui-4b",
            enableCloudBrain = prefs.getBoolean("enable_cloud_brain", true),
            enableUiTarsFallback = prefs.getBoolean("enable_ui_tars", false),
            uiTarsModel = prefs.getString("ui_tars_model", "bytedance/ui-tars-1.5-7b")
                ?: "bytedance/ui-tars-1.5-7b",
            defaultMode = mode,
            visionAttachMode = vision,
            confirmSensitiveActions = prefs.getBoolean("confirm_sensitive", true),
            confirmCountdownSeconds = prefs.getInt("confirm_countdown", 3),
            maxStepsPerTask = loadedMaxSteps,
            speechLanguage = prefs.getString("speech_lang", "id-ID") ?: "id-ID",
            speakReplies = prefs.getBoolean("speak_replies", false),
            themePreference = theme,
            enableGeminiLive = prefs.getBoolean("enable_gemini_live", true),
            geminiLiveVoice = prefs.getString("gemini_live_voice", "Aoede") ?: "Aoede",
            enablePrivacyRedaction = prefs.getBoolean("enable_privacy_redaction", true),
            enableGlidingCursor = prefs.getBoolean("enable_gliding_cursor", true),
            enableWakeWord = prefs.getBoolean("enable_wake_word", false),
            autoDuckMediaDuringLive = prefs.getBoolean("auto_volume_dip_live_v3", true),
            enableShizukuBackend = prefs.getBoolean("enable_shizuku_backend", true),
            enableMediaProjectionVision = prefs.getBoolean("enable_media_projection_vision", true),
            enableLiveAutonomousDelegation = prefs.getBoolean("enable_live_autonomous_delegation", true),
            preferGlmForAutonomousBrain = prefs.getBoolean("prefer_glm_autonomous_brain", true),
            chatGptOAuthSignedIn = prefs.getBoolean("chatgpt_oauth_signed_in", false),
            chatGptOAuthModel = prefs.getString("chatgpt_oauth_model", "gpt-6.2-sol") ?: "gpt-6.2-sol",
            preferChatGptForAutonomousBrain = prefs.getBoolean("prefer_chatgpt_autonomous_brain", true),
            enableWindowOnlyScreenshot = prefs.getBoolean("enable_window_only_screenshot", true),
            enableSpeculativePrewarm = prefs.getBoolean("enable_speculative_prewarm", true)
        )
        if (autoHealed) save(configObj)
        return configObj
    }

    private fun save(c: AgentConfig) {
        val editor = prefs.edit()
            .putInt("prefs_version", 5)
            .putString("cloud_provider", c.cloudProvider.name)
            .putString("openai_key", encryptCached("openai_key", c.openAiApiKey, prefs.getString("openai_key", "") ?: ""))
            .putString("gemini_key", encryptCached("gemini_key", c.geminiApiKey, prefs.getString("gemini_key", "") ?: ""))
            .putString("glm_key", encryptCached("glm_key", c.glmApiKey, prefs.getString("glm_key", "") ?: ""))
            .putString("openrouter_key", encryptCached("openrouter_key", c.openRouterApiKey, prefs.getString("openrouter_key", "") ?: ""))
            .putString("custom_model", c.customModelId)
            .putString("custom_base_url", c.customBaseUrl)
            .putString("glm_endpoint_mode", c.glmEndpointMode.name)
            .putString("glm_reasoning_effort", c.glmReasoningEffort)
            .putBoolean("enable_auto_fallback", c.enableAutoFallback)
            .putBoolean("enable_fast_path", c.enableFastPath)
            .putBoolean("enable_local_npu", c.enableLocalNpu)
            .putString("local_npu_url", c.localNpuBaseUrl)
            .putString("local_npu_model", c.localNpuModel)
            .putBoolean("enable_cloud_brain", c.enableCloudBrain)
            .putBoolean("enable_ui_tars", c.enableUiTarsFallback)
            .putString("ui_tars_model", c.uiTarsModel)
            .putString("default_mode", c.defaultMode.name)
            .putString("vision_mode", c.visionAttachMode.name)
            .putBoolean("confirm_sensitive", c.confirmSensitiveActions)
            .putInt("confirm_countdown", c.confirmCountdownSeconds)
            .putInt("max_steps", c.maxStepsPerTask)
            .putString("speech_lang", c.speechLanguage)
            .putBoolean("speak_replies", c.speakReplies)
            .putString("theme_pref", c.themePreference.name)
            .putBoolean("enable_gemini_live", c.enableGeminiLive)
            .putString("gemini_live_voice", c.geminiLiveVoice)
            .putBoolean("enable_privacy_redaction", c.enablePrivacyRedaction)
            .putBoolean("enable_gliding_cursor", c.enableGlidingCursor)
            .putBoolean("enable_wake_word", c.enableWakeWord)
            .putBoolean("auto_volume_dip_live_v3", c.autoDuckMediaDuringLive)
            .putBoolean("enable_shizuku_backend", c.enableShizukuBackend)
            .putBoolean("enable_media_projection_vision", c.enableMediaProjectionVision)
            .putBoolean("enable_live_autonomous_delegation", c.enableLiveAutonomousDelegation)
            .putBoolean("prefer_glm_autonomous_brain", c.preferGlmForAutonomousBrain)
            .putBoolean("chatgpt_oauth_signed_in", c.chatGptOAuthSignedIn)
            .putString("chatgpt_oauth_model", c.chatGptOAuthModel)
            .putBoolean("prefer_chatgpt_autonomous_brain", c.preferChatGptForAutonomousBrain)
            .putBoolean("enable_window_only_screenshot", c.enableWindowOnlyScreenshot)
            .putBoolean("enable_speculative_prewarm", c.enableSpeculativePrewarm)
        CloudProvider.entries.forEach { p ->
            val v = if (p == c.cloudProvider) c.customModelId else c.customModelsByProvider[p].orEmpty()
            editor.putString("custom_model_${p.name}", v)
        }
        editor.apply()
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
 * Guards against accidentally pasting an API key (OpenAI sk-..., Gemini AIza..., Z.ai hex.token)
 * into the Model ID field.
 */
fun looksLikeApiKey(value: String): Boolean {
    if (value.isBlank()) return false
    if (value.startsWith("sk-") || value.startsWith("AIza") || value.startsWith("gsk_")) return true
    // Z.ai / BigModel keys look like 32hex.16alnum (e.g. b0bbe075...rn9KBv...)
    if (Regex("^[0-9a-fA-F]{24,}\\.[A-Za-z0-9_-]{8,}$").matches(value)) return true
    return value.length >= 42 && !value.contains('/')
}

