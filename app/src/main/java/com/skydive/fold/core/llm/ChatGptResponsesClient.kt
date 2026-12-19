package com.skydive.fold.core.llm

import android.util.Log
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.perception.TimedVisualFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * OpenAI Responses API (`/v1/responses`) streaming multimodal client powered by the user's
 * direct ChatGPT subscription OAuth token (`chatgpt.tokens.use.direct`, `store: false`).
 *
 * Also streams real-time SSE `response.output_text.delta` chunks so Live Ink Drawing
 * (`SkyInkStreamParser`) can paint strokes onto Sky's sketchpad BEFORE the LLM even finishes!
 */
class ChatGptResponsesClient(
    private val oauthManager: ChatGptOAuthManager,
    private val modelId: String,
    private val tier: ExecutionTier,
    private val reasoningEffort: String? = null,
    private val realtimeChannel: ChatGptRealtimePrewarmChannel? = null
) : LlmClient {

    private val streamingClient: OkHttpClient = SkydiveHttpClient.shared.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        // SSE stream deadline is bounded across read iterations (supports drawing & deep reasoning)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override suspend fun decideNextAction(
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64Jpeg: String?,
        recentVisualFrames: List<TimedVisualFrame>,
        onStreamDelta: ((String) -> Unit)?
    ): LlmResponse = withContext(Dispatchers.IO) {
        val activeModel = modelId.trim().ifBlank { ChatGptOAuthManager.DEFAULT_CHATGPT_MODEL }

        // Fast-path: If a warm Realtime WebSocket channel is active for a `realtime/*` model,
        // execute directly against pre-uploaded `item_reference` frames (0 KB image re-upload!).
        if (realtimeChannel != null && (activeModel.startsWith("realtime/", true) || activeModel.contains("realtime", true))) {
            val wsAttempt = runCatching {
                realtimeChannel.executeWithPrewarmedContext(
                    modelId = activeModel,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    screenshotBase64Jpeg = screenshotBase64Jpeg,
                    tier = tier,
                    onStreamDelta = onStreamDelta
                )
            }.getOrNull()
            if (wsAttempt != null) return@withContext wsAttempt
        }

        val bearer = oauthManager.getValidBearerToken()
        val catalogEntry = oauthManager.findCatalogModel(activeModel)
        val resolvedEffort = when {
            !reasoningEffort.isNullOrBlank() -> {
                if (reasoningEffort.equals("high", true)) catalogEntry?.preferredDeepEffort() ?: "high"
                else reasoningEffort.lowercase()
            }
            else -> catalogEntry?.preferredFastEffort() ?: ChatGptOAuthManager.defaultFastEffortForSlug(activeModel)
        }

        try {
            return@withContext executeResponsesCall(
                bearer = bearer,
                activeModel = activeModel,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                screenshotBase64Jpeg = screenshotBase64Jpeg,
                recentVisualFrames = recentVisualFrames,
                effort = resolvedEffort,
                onStreamDelta = onStreamDelta
            )
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            // Auto-retry once without `reasoning` or without multi-image history if a specific model slug rejects them with 400
            if (msg.contains("HTTP 400")) {
                if (resolvedEffort != null) {
                    Log.w(TAG, "Model $activeModel rejected reasoning.effort=$resolvedEffort; retrying cleanly without reasoning param")
                    return@withContext executeResponsesCall(
                        bearer = bearer,
                        activeModel = activeModel,
                        systemPrompt = systemPrompt,
                        userPrompt = userPrompt,
                        screenshotBase64Jpeg = screenshotBase64Jpeg,
                        recentVisualFrames = if (recentVisualFrames.isNotEmpty()) emptyList() else recentVisualFrames,
                        effort = null,
                        onStreamDelta = onStreamDelta
                    )
                } else if (recentVisualFrames.isNotEmpty()) {
                    return@withContext executeResponsesCall(
                        bearer = bearer,
                        activeModel = activeModel,
                        systemPrompt = systemPrompt,
                        userPrompt = userPrompt,
                        screenshotBase64Jpeg = screenshotBase64Jpeg,
                        recentVisualFrames = emptyList(),
                        effort = null,
                        onStreamDelta = onStreamDelta
                    )
                }
            }
            throw e
        }
    }

    private suspend fun executeResponsesCall(
        bearer: String,
        activeModel: String,
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64Jpeg: String?,
        recentVisualFrames: List<TimedVisualFrame>,
        effort: String?,
        onStreamDelta: ((String) -> Unit)?
    ): LlmResponse {
        val started = System.currentTimeMillis()
        val bodyJson = buildResponsesRequestJson(
            model = activeModel,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            screenshotBase64Jpeg = screenshotBase64Jpeg,
            recentVisualFrames = recentVisualFrames,
            effort = effort
        )

        val request = Request.Builder()
            .url("${ChatGptOAuthManager.RESOURCE}/responses")
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream, application/json")
            .header("Accept-Encoding", "identity")
            .header("Authorization", "Bearer $bearer")
            .build()

        Log.d(TAG, "Calling ChatGPT /v1/responses model=$activeModel effort=$effort img=${screenshotBase64Jpeg?.length ?: 0}B frames=${recentVisualFrames.size}")

        streamingClient.newCall(request).awaitResponse().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty()
                Log.e(TAG, "ChatGPT Responses HTTP ${resp.code}: ${errBody.take(320)}")
                throw IOException("ChatGPT HTTP ${resp.code}: ${extractErrorDetail(errBody)}")
            }

            val bodyStream = resp.body?.byteStream()
                ?: throw IOException("Respons ChatGPT kosong")
            val parsedResult = parseResponsesAutoDetectStreamOrJson(
                stream = bodyStream,
                contentTypeHeader = resp.header("Content-Type").orEmpty(),
                onStreamDelta = onStreamDelta
            )

            val latency = System.currentTimeMillis() - started
            Log.d(TAG, "ChatGPT OK ($activeModel) in ${latency}ms in=${parsedResult.second.inputTokens} out=${parsedResult.second.outputTokens} text=${parsedResult.first.take(160)}")
            val payload = LlmJsonParser.parseActionPayload(parsedResult.first)
            return LlmResponse(
                payload = payload,
                usage = parsedResult.second,
                // Included in user's ChatGPT subscription ($0 incremental API charge!)
                estimatedCostUsd = 0.0,
                latencyMs = latency,
                tier = tier,
                rawText = parsedResult.first
            )
        }
    }

    companion object {
        private const val TAG = "SkydiveChatGptResp"
        private const val MAX_SSE_EVENT_BYTES = 512 * 1024

        fun buildResponsesRequestJson(
            model: String,
            systemPrompt: String,
            userPrompt: String,
            screenshotBase64Jpeg: String?,
            recentVisualFrames: List<TimedVisualFrame> = emptyList(),
            effort: String? = null
        ): JsonObject {
            val cleanModel = model.removePrefix("realtime/")
            return buildJsonObject {
                put("model", cleanModel)
                put("instructions", systemPrompt)
                put(
                    "input",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("role", "user")
                                if (!screenshotBase64Jpeg.isNullOrBlank()) {
                                    put(
                                        "content",
                                        buildJsonArray {
                                            add(
                                                buildJsonObject {
                                                    put("type", "input_text")
                                                    put("text", userPrompt)
                                                }
                                            )
                                            val nowMs = System.currentTimeMillis()
                                            recentVisualFrames.takeLast(3).forEachIndexed { idx, frame ->
                                                if (frame.jpegBase64.isNotBlank()) {
                                                    val agoSec = "%.1f".format(((nowMs - frame.timestampMs).coerceAtLeast(0L)) / 1000.0)
                                                    add(
                                                        buildJsonObject {
                                                            put("type", "input_text")
                                                            put("text", "[VISUAL HISTORY FRAME #${idx + 1} (-${agoSec}s, ${frame.regionHint})]:")
                                                        }
                                                    )
                                                    add(
                                                        buildJsonObject {
                                                            put("type", "input_image")
                                                            put("image_url", "data:image/jpeg;base64,${frame.jpegBase64}")
                                                        }
                                                    )
                                                }
                                            }
                                            if (recentVisualFrames.isNotEmpty()) {
                                                add(
                                                    buildJsonObject {
                                                        put("type", "input_text")
                                                        put("text", "[CURRENT LIVE SCREEN NOW (0.0s)]:")
                                                    }
                                                )
                                            }
                                            add(
                                                buildJsonObject {
                                                    put("type", "input_image")
                                                    put("image_url", "data:image/jpeg;base64,$screenshotBase64Jpeg")
                                                }
                                            )
                                        }
                                    )
                                } else {
                                    put("content", userPrompt)
                                }
                            }
                        )
                    }
                )
                put("store", false)
                put("stream", true)
                if (effort != null && effort in setOf("none", "minimal", "low", "medium", "high")) {
                    put("reasoning", buildJsonObject { put("effort", effort) })
                }
            }
        }

        /**
         * Auto-detects SSE (`event: ...` / `data: ...`) vs single JSON (`{...}`) directly from the
         * first non-whitespace byte of the response stream so missing or non-standard `Content-Type`
         * headers from OpenAI / proxies NEVER break streaming `/v1/responses` parsing!
         */
        fun parseResponsesAutoDetectStreamOrJson(
            stream: InputStream,
            contentTypeHeader: String = "",
            onStreamDelta: ((String) -> Unit)? = null
        ): Pair<String, TokenUsage> {
            if (contentTypeHeader.contains("event-stream", ignoreCase = true)) {
                return consumeResponsesSseStream(stream, onStreamDelta)
            }
            val pushback = java.io.PushbackInputStream(stream.buffered(), 64)
            val prefix = ByteArray(64)
            val n = pushback.read(prefix)
            if (n <= 0) throw IOException("Respons ChatGPT kosong")
            pushback.unread(prefix, 0, n)

            val preview = String(prefix, 0, n, Charsets.UTF_8)
                .removePrefix("\uFEFF")
                .trimStart()
            return if (preview.startsWith("{")) {
                val rawJson = pushback.readBytes().toString(Charsets.UTF_8)
                extractCompletedResponsesObject(LlmJsonParser.json.parseToJsonElement(rawJson).jsonObject)
            } else {
                consumeResponsesSseStream(pushback, onStreamDelta)
            }
        }

        /**
         * Reads SSE `data: {...}` events immediately on brace balance (even across proxies that wrap lines),
         * dispatching `response.output_text.delta` chunks live to `onStreamDelta`.
         */
        fun consumeResponsesSseStream(
            stream: InputStream,
            onStreamDelta: ((String) -> Unit)? = null
        ): Pair<String, TokenUsage> {
            val streamed = StringBuilder()
            var completedResponse: JsonObject? = null

            readSseDataObjects(stream) { data ->
                if (data == "[DONE]") return@readSseDataObjects true
                val event = LlmJsonParser.json.parseToJsonElement(data).jsonObject
                when (event["type"]?.jsonPrimitive?.contentOrNull) {
                    "response.output_text.delta" -> {
                        val part = event["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (part.isNotEmpty()) {
                            streamed.append(part)
                            onStreamDelta?.invoke(part)
                        }
                    }
                    "response.refusal.done", "response.refusal.delta" -> {
                        throw IOException("Permintaan ditolak oleh kebijakan model ChatGPT.")
                    }
                    "response.failed", "response.incomplete", "error" -> {
                        throw IOException(extractErrorDetail(data))
                    }
                    "response.completed" -> {
                        completedResponse = event["response"]?.jsonObject
                    }
                }
                false
            }

            val completed = completedResponse
            return if (completed != null) {
                extractCompletedResponsesObject(completed, fallbackText = streamed.toString())
            } else if (streamed.isNotBlank()) {
                streamed.toString() to TokenUsage()
            } else {
                throw IOException("Stream respons ChatGPT berakhir tanpa output teks")
            }
        }

        fun extractCompletedResponsesObject(
            responseObj: JsonObject,
            fallbackText: String = ""
        ): Pair<String, TokenUsage> {
            val errEl = responseObj["error"]
            if (errEl is JsonObject) {
                throw IOException(extractErrorDetail(errEl.toString()))
            }
            val outputArr = responseObj["output"]?.jsonArray
            val sb = StringBuilder()
            outputArr?.forEach { itemEl ->
                val item = itemEl as? JsonObject ?: return@forEach
                if (item["type"]?.jsonPrimitive?.contentOrNull == "reasoning") return@forEach
                if (item["type"]?.jsonPrimitive?.contentOrNull == "message") {
                    item["content"]?.jsonArray?.forEach { partEl ->
                        val part = partEl as? JsonObject ?: return@forEach
                        val pType = part["type"]?.jsonPrimitive?.contentOrNull
                        if (pType == "refusal") {
                            throw IOException("Model menolak permintaan ini.")
                        }
                        if (pType == "output_text" || pType == "text") {
                            sb.append(part["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                        }
                    }
                }
            }
            val finalText = sb.toString().trim().ifBlank { fallbackText.trim() }
            if (finalText.isBlank()) throw IOException("ChatGPT mengembalikan output kosong")

            val usageObj = responseObj["usage"] as? JsonObject
            val inTok = usageObj?.get("input_tokens")?.jsonPrimitive?.intOrNull ?: 0
            val outTok = usageObj?.get("output_tokens")?.jsonPrimitive?.intOrNull ?: 0
            val cachedTok = (usageObj?.get("input_tokens_details") as? JsonObject)
                ?.get("cached_tokens")?.jsonPrimitive?.intOrNull ?: 0

            return finalText to TokenUsage(
                inputTokens = inTok,
                cachedInputTokens = cachedTok,
                outputTokens = outTok
            )
        }

        private fun readSseDataObjects(stream: InputStream, onEvent: (String) -> Boolean) {
            val lineBuf = ByteArrayOutputStream()
            val pendingJson = StringBuilder()
            val chunk = ByteArray(8192)
            var braceDepth = 0
            var skipLf = false
            var firstLine = true

            fun processLine(): Boolean {
                val decoded = lineBuf.toByteArray().toString(Charsets.UTF_8)
                val line = if (firstLine) decoded.removePrefix("\uFEFF") else decoded
                firstLine = false
                lineBuf.reset()
                if (!line.startsWith("data:") && line != "data") return false
                val payload = line.substringAfter(':', "").trim(' ', '\t')
                if (payload == "[DONE]") return onEvent("[DONE]")
                if (payload.isEmpty()) return false
                braceDepth += countJsonBraceBalance(payload)
                if (braceDepth > 0) {
                    pendingJson.append(payload).append('\n')
                    require(pendingJson.length <= MAX_SSE_EVENT_BYTES) { "SSE event too large" }
                    return false
                }
                val complete = if (pendingJson.isEmpty()) payload else pendingJson.append(payload).toString().trim()
                pendingJson.setLength(0)
                braceDepth = 0
                return onEvent(complete)
            }

            while (true) {
                val n = stream.read(chunk)
                if (n < 0) break
                var start = 0
                for (i in 0 until n) {
                    val b = chunk[i].toInt()
                    if (skipLf) {
                        skipLf = false
                        if (b == '\n'.code) {
                            start = i + 1
                            continue
                        }
                    }
                    if (b != '\n'.code && b != '\r'.code) continue
                    skipLf = (b == '\r'.code)
                    lineBuf.write(chunk, start, i - start)
                    require(lineBuf.size() <= MAX_SSE_EVENT_BYTES) { "SSE line too large" }
                    if (processLine()) return
                    start = i + 1
                }
                lineBuf.write(chunk, start, n - start)
                require(lineBuf.size() <= MAX_SSE_EVENT_BYTES) { "SSE line too large" }
            }
            if (lineBuf.size() > 0) processLine()
        }

        private fun countJsonBraceBalance(segment: String): Int {
            var depth = 0
            var inQuotes = false
            var i = 0
            while (i < segment.length) {
                when (segment[i++]) {
                    '"' -> inQuotes = !inQuotes
                    '\\' -> if (inQuotes && i < segment.length) i++
                    '{' -> if (!inQuotes) depth++
                    '}' -> if (!inQuotes) depth--
                }
            }
            return depth
        }

        private fun extractErrorDetail(raw: String): String {
            return runCatching {
                val obj = LlmJsonParser.json.parseToJsonElement(raw).jsonObject
                val err = (obj["error"] as? JsonObject)
                    ?: (obj["response"] as? JsonObject)?.get("error") as? JsonObject
                    ?: obj
                val msg = err["message"]?.jsonPrimitive?.contentOrNull
                val code = err["code"]?.jsonPrimitive?.contentOrNull
                when {
                    !msg.isNullOrBlank() && !code.isNullOrBlank() -> "$msg ($code)"
                    !msg.isNullOrBlank() -> msg
                    !code.isNullOrBlank() -> code
                    else -> raw.take(180)
                }
            }.getOrDefault(raw.take(180))
        }
    }
}
