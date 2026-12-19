package com.skydive.fold.core.llm

import android.util.Log
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.perception.TimedVisualFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class OpenAiCompatibleClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val modelId: String,
    private val tier: ExecutionTier = ExecutionTier.CLOUD_FRONTIER
) : LlmClient {

    private val httpClient: OkHttpClient = SkydiveHttpClient.shared.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    override suspend fun decideNextAction(
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64Jpeg: String?,
        recentVisualFrames: List<TimedVisualFrame>,
        onStreamDelta: ((String) -> Unit)?
    ): LlmResponse = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val body = ProviderAdapters.buildOpenAiRequest(modelId, systemPrompt, userPrompt, screenshotBase64Jpeg)
        val url = ProviderAdapters.openAiChatCompletionsUrl(baseUrl)
        val builder = Request.Builder().url(url).post(body.toString().toRequestBody(JSON))
        ProviderAdapters.openAiAuthHeaders(apiKey).forEach { (k, v) -> builder.header(k, v) }
        Log.d(TAG, "Calling OpenAI-compatible model=$modelId")
        httpClient.newCall(builder.build()).awaitResponse().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("OpenAI-compatible API ${resp.code}: ${raw.take(180)}")
            }
            val text = ProviderAdapters.extractOpenAiText(raw)
            if (text.isBlank()) throw IOException("OpenAI-compatible API returned an empty response")
            val usageObj = runCatching {
                LlmJsonParser.json.parseToJsonElement(raw).jsonObject["usage"]?.jsonObject
            }.getOrNull()
            val usage = TokenUsage(
                inputTokens = usageObj?.get("prompt_tokens")?.jsonPrimitive?.intOrNull ?: 0,
                outputTokens = usageObj?.get("completion_tokens")?.jsonPrimitive?.intOrNull ?: 0
            )
            LlmResponse(
                payload = LlmJsonParser.parseActionPayload(text),
                usage = usage,
                estimatedCostUsd = LlmJsonParser.estimateCostUsd(modelId, usage, isLocal = false),
                latencyMs = System.currentTimeMillis() - started,
                tier = tier,
                rawText = text
            )
        }
    }

    suspend fun testConnection(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        try {
            decideNextAction(
                systemPrompt = "Return valid JSON only: {\"action\":\"done\",\"answer\":\"OK\"}",
                userPrompt = "Ping"
            )
            true to "Connected ($modelId · ${System.currentTimeMillis() - started} ms)"
        } catch (e: Throwable) {
            false to (e.message ?: "Could not reach the OpenAI-compatible endpoint")
        }
    }

    companion object {
        private const val TAG = "SkydiveOpenAi"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
