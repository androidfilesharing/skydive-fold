package com.skydive.fold.core.llm

import android.util.Log
import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.perception.TimedVisualFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class LocalGgufClient(
    private val config: AgentConfig
) : LlmClient {

    override suspend fun decideNextAction(
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64Jpeg: String?,
        recentVisualFrames: List<TimedVisualFrame>,
        onStreamDelta: ((String) -> Unit)?
    ): LlmResponse = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val localSystem = if (systemPrompt.contains("package_or_name")) {
            systemPrompt
        } else {
            LocalGgufPromptFormatter.localSystemPrompt(systemPrompt)
        }
        val truncatedUser = LocalGgufPromptFormatter.truncateUserPrompt(
            userPrompt,
            LocalGgufSettings.ON_DEVICE_UI_CHAR_BUDGET + 800
        )
        val (loaded, loadMsg) = LocalGgufRuntime.load(config)
        if (!loaded) {
            throw IllegalStateException(loadMsg)
        }
        val prompt = LocalGgufRuntime.applyChatTemplate(localSystem, truncatedUser)
        Log.d(TAG, "Running on-device GGUF inference")
        val raw = LocalGgufRuntime.generate(config, prompt)
        if (raw.isBlank()) {
            throw IllegalStateException("On-device generation was cancelled or returned no text.")
        }
        onStreamDelta?.invoke(raw)
        val payload = LocalGgufPromptFormatter.parseActionJson(raw)
        runCatching { Log.i(TAG, "On-device GGUF output chars=${raw.length} action=${payload.action}") }
        LlmResponse(
            payload = payload,
            estimatedCostUsd = 0.0,
            latencyMs = System.currentTimeMillis() - started,
            tier = ExecutionTier.LOCAL_GGUF,
            rawText = raw
        )
    }

    suspend fun testConnection(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val errors = LocalGgufSettings.validate(config)
        if (errors.isNotEmpty()) return@withContext false to errors.first()
        if (!File(config.localGgufModelPath).isFile) {
            return@withContext false to "The selected GGUF file is missing."
        }
        if (!LlamaNative.loadedLibrary) {
            return@withContext false to "The on-device llama.cpp runtime is unavailable."
        }
        val (ok, msg) = LocalGgufRuntime.load(config)
        if (!ok) return@withContext false to msg
        true to "On-device runtime ready (${config.localGgufFileName})"
    }

    companion object {
        private const val TAG = "LocalGgufClient"
    }
}
