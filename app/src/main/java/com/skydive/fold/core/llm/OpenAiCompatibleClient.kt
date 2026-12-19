package com.skydive.fold.core.llm

import android.util.Log
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.perception.TimedVisualFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Universal OpenAI-compatible multimodal client.
 * Powers:
 *  - Z.ai / BigModel (glm-5.4 with generous reasoning token headroom)
 *  - OpenAI (gpt-6.1-terra)
 *  - OpenRouter (openai/gpt-6.1-terra, bytedance/ui-tars-1.5-7b)
 *  - On-Device Local NPU llama.cpp server (e.g. Sico-GUI-4B at http://127.0.0.1:8080/v1)
 */
class OpenAiCompatibleClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val modelId: String,
    private val tier: ExecutionTier,
    private val isLocal: Boolean = false,
    private val reasoningEffort: String? = null
) : LlmClient {

    private val httpClient: OkHttpClient = SkydiveHttpClient.shared.newBuilder()
        .connectTimeout(if (isLocal) 4 else 12, TimeUnit.SECONDS)
        .readTimeout(
            when {
                isLocal -> 25L
                reasoningEffort.equals("high", ignoreCase = true) || reasoningEffort.equals("max", ignoreCase = true) -> 35L
                else -> 22L
            },
            TimeUnit.SECONDS
        )
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    override suspend fun decideNextAction(
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64Jpeg: String?,
        recentVisualFrames: List<TimedVisualFrame>,
        onStreamDelta: ((String) -> Unit)?
    ): LlmResponse = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trimEnd('/')
        val isZaiFamily = cleanBase.contains("api.z.ai/api/")
        val zaiKeyHash = if (isZaiFamily) apiKey.hashCode() else 0
        val stickyZai = if (isZaiFamily) getStickyZaiBase(zaiKeyHash) else null

        val endpointsToTry = buildList {
            if (stickyZai != null) add(stickyZai)
            if (cleanBase !in this) add(cleanBase)
            // Auto-probe Z.ai Coding Plan <-> Standard PaaS if one returns 1113/401/403/404!
            if (cleanBase.contains("api.z.ai/api/paas/v4") && "https://api.z.ai/api/coding/paas/v4" !in this) {
                add("https://api.z.ai/api/coding/paas/v4")
            } else if (cleanBase.contains("api.z.ai/api/coding/paas/v4") && "https://api.z.ai/api/paas/v4" !in this) {
                add("https://api.z.ai/api/paas/v4")
            }
        }

        var lastErr: Exception? = null
        for ((idx, currentBase) in endpointsToTry.withIndex()) {
            try {
                val res = callCompletionEndpoint(currentBase, systemPrompt, userPrompt, screenshotBase64Jpeg, recentVisualFrames)
                if (isZaiFamily) rememberStickyZaiBase(zaiKeyHash, currentBase)
                return@withContext res
            } catch (e: IOException) {
                lastErr = e
                val msg = e.message.orEmpty()
                // If an endpoint accepts 1 image_url but rejects multi-image arrays with HTTP 400, retry with current frame first!
                if (recentVisualFrames.isNotEmpty() && !screenshotBase64Jpeg.isNullOrBlank() && msg.contains("API 400")) {
                    val singleImgAttempt = runCatching {
                        callCompletionEndpoint(currentBase, systemPrompt, userPrompt, screenshotBase64Jpeg, emptyList())
                    }.getOrNull()
                    if (singleImgAttempt != null) {
                        if (isZaiFamily) rememberStickyZaiBase(zaiKeyHash, currentBase)
                        return@withContext singleImgAttempt
                    }
                }
                // Graceful text-only retry if a custom/text-only model rejects image_url with HTTP 400
                if (!screenshotBase64Jpeg.isNullOrBlank() &&
                    msg.contains("API 400") &&
                    (msg.contains("image", ignoreCase = true) ||
                        msg.contains("vision", ignoreCase = true) ||
                        msg.contains("multimodal", ignoreCase = true) ||
                        msg.contains("content", ignoreCase = true))
                ) {
                    Log.w(TAG, "Model $modelId rejected image_url on $currentBase; retrying cleanly with rich UI Tree text")
                    val textRes = callCompletionEndpoint(currentBase, systemPrompt, userPrompt, null, emptyList())
                    if (isZaiFamily) rememberStickyZaiBase(zaiKeyHash, currentBase)
                    return@withContext textRes
                }
                val isEndpointPlanMismatch = msg.contains("1113") ||
                    msg.contains("API 401") ||
                    msg.contains("API 403") ||
                    msg.contains("API 404")
                if (!isEndpointPlanMismatch || idx == endpointsToTry.lastIndex) {
                    throw e
                }
                if (isZaiFamily && currentBase == stickyZai) clearStickyZaiBase(zaiKeyHash)
                Log.w(TAG, "Z.ai endpoint $currentBase returned plan/endpoint error, probing alternate Z.ai endpoint...")
            }
        }
        throw (lastErr ?: IOException("Gagal memanggil API"))
    }

    private suspend fun callCompletionEndpoint(
        activeBaseUrl: String,
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64Jpeg: String?,
        recentVisualFrames: List<TimedVisualFrame> = emptyList()
    ): LlmResponse {
        val started = System.currentTimeMillis()
        val endpoint = "$activeBaseUrl/chat/completions"
        val detailMode = if (reasoningEffort.equals("high", ignoreCase = true) || reasoningEffort.equals("max", ignoreCase = true)) "high" else "auto"

        val userContent: Any = if (!screenshotBase64Jpeg.isNullOrBlank()) {
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("type", "text")
                        put("text", userPrompt)
                    }
                )
                val nowMs = System.currentTimeMillis()
                recentVisualFrames.takeLast(3).forEachIndexed { idx, frame ->
                    if (frame.jpegBase64.isNotBlank()) {
                        val agoSec = "%.1f".format(((nowMs - frame.timestampMs).coerceAtLeast(0L)) / 1000.0)
                        add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", "[VISUAL HISTORY FRAME #${idx + 1} (-${agoSec}s, ${frame.regionHint})]:")
                            }
                        )
                        add(
                            buildJsonObject {
                                put("type", "image_url")
                                put(
                                    "image_url",
                                    buildJsonObject {
                                        put("url", "data:image/jpeg;base64,${frame.jpegBase64}")
                                        put("detail", "auto")
                                    }
                                )
                            }
                        )
                    }
                }
                if (recentVisualFrames.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put("type", "text")
                            put("text", "[CURRENT LIVE SCREEN NOW (0.0s)]:")
                        }
                    )
                }
                add(
                    buildJsonObject {
                        put("type", "image_url")
                        put(
                            "image_url",
                            buildJsonObject {
                                put("url", "data:image/jpeg;base64,$screenshotBase64Jpeg")
                                put("detail", detailMode)
                            }
                        )
                    }
                )
            }
        } else {
            JsonPrimitive(userPrompt)
        }

        val isGlmEndpoint = baseUrl.contains("z.ai") || baseUrl.contains("bigmodel.cn") ||
            modelId.lowercase().contains("glm")

        val bodyJson = buildJsonObject {
            put("model", modelId)
            put("temperature", if (isGlmEndpoint) 0.3 else 0.15)
            // Generous token headroom so reasoning_content NEVER truncates final JSON output!
            put("max_tokens", 4096)
            if (!isLocal && !isGlmEndpoint) {
                put(
                    "response_format",
                    buildJsonObject { put("type", "json_object") }
                )
            }
            val resolvedEffort = when (reasoningEffort?.lowercase()?.trim()) {
                "auto" -> "low"
                "max" -> "high"
                "low", "medium", "high" -> reasoningEffort.lowercase().trim()
                else -> null
            }
            if (!resolvedEffort.isNullOrBlank() && isGlmEndpoint) {
                put("reasoning_effort", resolvedEffort)
            }
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        }
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            when (userContent) {
                                is JsonArray -> put("content", userContent)
                                is JsonPrimitive -> put("content", userContent)
                            }
                        }
                    )
                }
            )
        }

        Log.d(TAG, "Calling $endpoint model=$modelId effort=$reasoningEffort img=${screenshotBase64Jpeg?.length ?: 0}B")

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Content-Type", "application/json")

        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }
        if (baseUrl.contains("openrouter.ai")) {
            reqBuilder.header("HTTP-Referer", "https://skydive-fold.local")
            reqBuilder.header("X-Title", "Skydive Fold")
        }

        httpClient.newCall(reqBuilder.build()).awaitResponse().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                Log.e(TAG, "API HTTP ${resp.code}: ${rawBody.take(300)}")
                throw IOException("API ${resp.code}: ${extractReadableError(rawBody)}")
            }

            val root = LlmJsonParser.json.parseToJsonElement(rawBody).jsonObject
            val msgObj = root["choices"]?.jsonArray
                ?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject

            // Use contentOrNull so JSON `"content": null` NEVER becomes literal string "null"!
            val contentText = msgObj?.get("content")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { msgObj?.get("reasoning_content")?.jsonPrimitive?.contentOrNull?.trim().orEmpty() }

            if (contentText.isBlank()) {
                throw IOException("Model ($modelId) mengembalikan respons kosong")
            }

            val usageObj = root["usage"] as? JsonObject
            val promptTokens = usageObj?.get("prompt_tokens")?.jsonPrimitive?.intOrNull ?: 0
            val completionTokens = usageObj?.get("completion_tokens")?.jsonPrimitive?.intOrNull ?: 0
            val cachedTokens = (usageObj?.get("prompt_tokens_details") as? JsonObject)
                ?.get("cached_tokens")?.jsonPrimitive?.intOrNull ?: 0

            val usage = TokenUsage(
                inputTokens = promptTokens,
                cachedInputTokens = cachedTokens,
                outputTokens = completionTokens
            )
            val latency = System.currentTimeMillis() - started
            Log.d(TAG, "API OK ($modelId) in ${latency}ms out=${completionTokens}tok text=${contentText.take(160)}")

            val payload = LlmJsonParser.parseActionPayload(contentText)

            return LlmResponse(
                payload = payload,
                usage = usage,
                estimatedCostUsd = LlmJsonParser.estimateCostUsd(modelId, usage, isLocal),
                latencyMs = latency,
                tier = tier,
                rawText = contentText
            )
        }
    }

    suspend fun pingHealth(): Boolean = withContext(Dispatchers.IO) {
        val url = baseUrl.trimEnd('/').removeSuffix("/v1") + "/health"
        runCatching {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).awaitResponse().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun testConnection(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        runCatching {
            decideNextAction(
                systemPrompt = "Return valid JSON only: {\"action\":\"done\",\"answer\":\"OK\"}",
                userPrompt = "Ping",
                screenshotBase64Jpeg = null
            )
            val ms = System.currentTimeMillis() - started
            true to "Terhubung ($modelId · ${ms} ms)"
        }.getOrElse { e ->
            false to (e.message ?: "Gagal terhubung ke $modelId")
        }
    }

    private fun extractReadableError(raw: String): String {
        return runCatching {
            val obj = LlmJsonParser.json.parseToJsonElement(raw).jsonObject
            obj["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull ?: raw.take(180)
        }.getOrDefault(raw.take(180))
    }

    companion object {
        private const val TAG = "SkydiveOpenAI"
        private val stickyZaiBaseByKeyHash = java.util.concurrent.ConcurrentHashMap<Int, Pair<String, Long>>()

        private fun getStickyZaiBase(keyHash: Int): String? {
            val (url, ts) = stickyZaiBaseByKeyHash[keyHash] ?: return null
            return if (System.currentTimeMillis() - ts < 1_800_000L) url else null
        }

        private fun rememberStickyZaiBase(keyHash: Int, url: String) {
            stickyZaiBaseByKeyHash[keyHash] = url to System.currentTimeMillis()
        }

        private fun clearStickyZaiBase(keyHash: Int) {
            stickyZaiBaseByKeyHash.remove(keyHash)
        }
    }
}
