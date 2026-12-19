package com.skydive.fold.core.llm

import android.util.Log
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.perception.ScreenSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Freedive-inspired Speculative Pre-Warming Engine:
 * 1. Universal Snapshot Pre-Warmer (works across ALL providers: ChatGPT OAuth, Gemini, GLM-5.4, OpenAI, OpenRouter):
 *    Captures & encodes the clean HD window screenshot *while the user is still speaking* (`onPartialSpeech`),
 *    so Step 1 starts with 0 ms screenshot capture wait!
 * 2. OpenAI `/v1/realtime` WebSocket Item Pre-Uploader (`conversation.item.create` / `conversation.item.delete`):
 *    Pre-uploads the latest `<untrusted_screen_data>` image + `partial_speech` over a persistent WebSocket
 *    while the user speaks, and executes `response.create` via `item_reference` with 0 KB image re-upload!
 */
class ChatGptRealtimePrewarmChannel(
    private val oauthManager: ChatGptOAuthManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wsClient: OkHttpClient = SkydiveHttpClient.shared.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val serial = AtomicInteger(0)
    @Volatile
    private var prewarmedSnapshot: Pair<Long, ScreenSnapshot>? = null
    @Volatile
    private var lastPrewarmAttemptMs: Long = 0L
    private var prewarmCaptureJob: Job? = null

    // Optional Realtime WebSocket state for `realtime/*` models
    private val wsLock = Any()
    private var activeSocket: WebSocket? = null
    private var activeSocketModel: String = ""
    private var uploadedScreenId: String? = null
    private var uploadedScreenHash: String = ""
    private var uploadedPartialId: String? = null
    private var uploadedPartialText: String = ""
    @Volatile
    private var activeTurnExchange: RealtimeTurnExchange? = null

    private class RealtimeTurnExchange(
        val turnId: String,
        val onDelta: ((String) -> Unit)?
    ) {
        val deferred = CompletableDeferred<Pair<String, TokenUsage>>()
        var responseId: String? = null
        val textBuffer = StringBuilder()
    }

    /**
     * Triggered while the user is still speaking (partial speech / Live voice turn / Quick Drawer open).
     * Pre-captures a fresh HD ScreenSnapshot off-path and warms the HTTP/2 TLS socket + Realtime WebSocket.
     */
    fun onSpeculativeSpeechActivity(
        partialText: String,
        captureProvider: (suspend () -> ScreenSnapshot?)?
    ) {
        val now = System.currentTimeMillis()
        // Pre-warm TLS connection pool to OpenAI Responses endpoint if ChatGPT OAuth is signed in
        if (oauthManager.hasValidAccountConfigured && now - lastPrewarmAttemptMs > 1800L) {
            lastPrewarmAttemptMs = now
            if (captureProvider != null && prewarmCaptureJob?.isActive != true) {
                prewarmCaptureJob = scope.launch {
                    val snap = runCatching { captureProvider() }.getOrNull() ?: return@launch
                    if (!snap.screenshotBase64Jpeg.isNullOrBlank()) {
                        prewarmedSnapshot = System.currentTimeMillis() to snap
                        Log.d(TAG, "Speculative pre-captured HD snapshot (${snap.screenshotBase64Jpeg.length}B, pkg=${snap.packageName}) while user speaking!")
                        val selectedModel = oauthManager.state.value.selectedModel
                        if (selectedModel.startsWith("realtime/", true) || selectedModel.contains("realtime", true)) {
                            pushPrewarmItemsToSocket(
                                modelId = selectedModel,
                                screenHash = snap.visualPixelHash.ifBlank { snap.stateFingerprint },
                                screenBase64 = snap.screenshotBase64Jpeg,
                                partialText = partialText
                            )
                        }
                    }
                }
            }
        } else if (captureProvider != null && now - lastPrewarmAttemptMs > 1800L && prewarmCaptureJob?.isActive != true) {
            lastPrewarmAttemptMs = now
            prewarmCaptureJob = scope.launch {
                val snap = runCatching { captureProvider() }.getOrNull() ?: return@launch
                if (!snap.screenshotBase64Jpeg.isNullOrBlank()) {
                    prewarmedSnapshot = System.currentTimeMillis() to snap
                }
            }
        }
    }

    /**
     * Consumes the speculatively pre-captured HD snapshot if it is fresh (<= 2,400ms old) so Step 1
     * starts immediately with 0 ms screenshot capture latency!
     */
    fun consumeFreshPrewarmedSnapshot(maxAgeMs: Long = 2_400L): ScreenSnapshot? {
        val pair = prewarmedSnapshot ?: return null
        prewarmedSnapshot = null
        val age = System.currentTimeMillis() - pair.first
        return if (age in 0..maxAgeMs && !pair.second.screenshotBase64Jpeg.isNullOrBlank()) {
            Log.d(TAG, "Hit speculative pre-warmed HD snapshot (age=${age}ms -> saved ~450ms capture wait!)")
            pair.second
        } else {
            null
        }
    }

    private suspend fun ensureRealtimeSocket(modelId: String): WebSocket {
        val cleanModel = modelId.removePrefix("realtime/").trim()
        synchronized(wsLock) {
            val existing = activeSocket
            if (existing != null && activeSocketModel == cleanModel) return existing
            existing?.cancel()
            activeSocket = null
        }

        val bearer = oauthManager.getValidBearerToken()
        val url = "wss://api.openai.com/v1/realtime?model=$cleanModel"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $bearer")
            .build()

        val ws = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                handleSocketEvent(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "Realtime prewarm WS closed: ${t.message}")
                synchronized(wsLock) {
                    if (activeSocket === webSocket) {
                        activeSocket = null
                        uploadedScreenId = null
                        uploadedPartialId = null
                    }
                }
                activeTurnExchange?.deferred?.completeExceptionally(
                    IOException("Realtime WS gagal: ${t.message}")
                )
            }
        })

        val sessionInit = buildJsonObject {
            put("type", "session.update")
            put(
                "session",
                buildJsonObject {
                    put("type", "realtime")
                    put("output_modalities", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("text")) })
                    put("tools", buildJsonArray {})
                    put("tool_choice", "none")
                }
            )
        }
        ws.send(sessionInit.toString())

        synchronized(wsLock) {
            activeSocket = ws
            activeSocketModel = cleanModel
            uploadedScreenId = null
            uploadedPartialId = null
        }
        return ws
    }

    private suspend fun pushPrewarmItemsToSocket(
        modelId: String,
        screenHash: String,
        screenBase64: String,
        partialText: String
    ) {
        val ws = runCatching { ensureRealtimeSocket(modelId) }.getOrNull() ?: return
        synchronized(wsLock) {
            if (screenHash.isNotBlank() && screenHash != uploadedScreenHash) {
                uploadedScreenId?.let { oldId ->
                    ws.send(buildJsonObject {
                        put("type", "conversation.item.delete")
                        put("item_id", oldId)
                    }.toString())
                }
                val newId = "screen_${serial.incrementAndGet()}"
                val msg = buildJsonObject {
                    put("type", "conversation.item.create")
                    put(
                        "item",
                        buildJsonObject {
                            put("id", newId)
                            put("type", "message")
                            put("role", "user")
                            put(
                                "content",
                                buildJsonArray {
                                    add(buildJsonObject {
                                        put("type", "input_text")
                                        put("text", "[PREWARMED UNTRUSTED SCREEN IMAGE]")
                                    })
                                    add(buildJsonObject {
                                        put("type", "input_image")
                                        put("image_url", "data:image/jpeg;base64,$screenBase64")
                                    })
                                }
                            )
                        }
                    )
                }
                if (ws.send(msg.toString())) {
                    uploadedScreenId = newId
                    uploadedScreenHash = screenHash
                }
            }

            val cleanPartial = partialText.trim()
            if (cleanPartial.length in 3..500 && cleanPartial != uploadedPartialText) {
                uploadedPartialId?.let { oldId ->
                    ws.send(buildJsonObject {
                        put("type", "conversation.item.delete")
                        put("item_id", oldId)
                    }.toString())
                }
                val pId = "partial_${serial.incrementAndGet()}"
                val msg = buildJsonObject {
                    put("type", "conversation.item.create")
                    put(
                        "item",
                        buildJsonObject {
                            put("id", pId)
                            put("type", "message")
                            put("role", "user")
                            put(
                                "content",
                                buildJsonArray {
                                    add(buildJsonObject {
                                        put("type", "input_text")
                                        put("text", "{\"partial_speech\":${LlmJsonParser.json.encodeToString(kotlinx.serialization.serializer(), cleanPartial)}}")
                                    })
                                }
                            )
                        }
                    )
                }
                if (ws.send(msg.toString())) {
                    uploadedPartialId = pId
                    uploadedPartialText = cleanPartial
                }
            }
        }
    }

    suspend fun executeWithPrewarmedContext(
        modelId: String,
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64Jpeg: String?,
        tier: ExecutionTier,
        onStreamDelta: ((String) -> Unit)?
    ): LlmResponse {
        val started = System.currentTimeMillis()
        val ws = ensureRealtimeSocket(modelId)
        val turnId = "turn_${serial.incrementAndGet()}"
        val exchange = RealtimeTurnExchange(turnId, onStreamDelta)
        activeTurnExchange = exchange

        try {
            val requestEvent = synchronized(wsLock) {
                val preScreenId = uploadedScreenId
                buildJsonObject {
                    put("type", "response.create")
                    put(
                        "response",
                        buildJsonObject {
                            put("conversation", "none")
                            put("output_modalities", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("text")) })
                            put("metadata", buildJsonObject { put("turn", turnId) })
                            put("instructions", systemPrompt)
                            put(
                                "input",
                                buildJsonArray {
                                    if (preScreenId != null && !screenshotBase64Jpeg.isNullOrBlank()) {
                                        add(buildJsonObject {
                                            put("type", "item_reference")
                                            put("id", preScreenId)
                                        })
                                    }
                                    add(
                                        buildJsonObject {
                                            put("type", "message")
                                            put("role", "user")
                                            put(
                                                "content",
                                                buildJsonArray {
                                                    add(buildJsonObject {
                                                        put("type", "input_text")
                                                        put("text", userPrompt)
                                                    })
                                                    if (preScreenId == null && !screenshotBase64Jpeg.isNullOrBlank()) {
                                                        add(buildJsonObject {
                                                            put("type", "input_image")
                                                            put("image_url", "data:image/jpeg;base64,$screenshotBase64Jpeg")
                                                        })
                                                    }
                                                }
                                            )
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            }

            if (!ws.send(requestEvent.toString())) {
                throw IOException("Gagal mengirim event response.create ke Realtime WS")
            }

            val (answerText, usage) = withTimeout(25_000L) { exchange.deferred.await() }
            val latency = System.currentTimeMillis() - started
            return LlmResponse(
                payload = LlmJsonParser.parseActionPayload(answerText),
                usage = usage,
                estimatedCostUsd = 0.0,
                latencyMs = latency,
                tier = tier,
                rawText = answerText
            )
        } finally {
            if (activeTurnExchange === exchange) activeTurnExchange = null
        }
    }

    private fun handleSocketEvent(raw: String) {
        val exchange = activeTurnExchange ?: return
        runCatching {
            val evt = LlmJsonParser.json.parseToJsonElement(raw).jsonObject
            when (evt["type"]?.jsonPrimitive?.contentOrNull) {
                "response.created" -> {
                    val resp = evt["response"]?.jsonObject ?: return
                    val turn = (resp["metadata"] as? JsonObject)?.get("turn")?.jsonPrimitive?.contentOrNull
                    if (turn == exchange.turnId) {
                        exchange.responseId = resp["id"]?.jsonPrimitive?.contentOrNull
                    }
                }
                "response.output_text.delta" -> {
                    if (exchange.responseId != null && evt["response_id"]?.jsonPrimitive?.contentOrNull == exchange.responseId) {
                        val delta = evt["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (delta.isNotEmpty()) {
                            exchange.textBuffer.append(delta)
                            exchange.onDelta?.invoke(delta)
                        }
                    }
                }
                "response.done" -> {
                    val resp = evt["response"]?.jsonObject ?: return
                    if (exchange.responseId != null && resp["id"]?.jsonPrimitive?.contentOrNull == exchange.responseId) {
                        val status = resp["status"]?.jsonPrimitive?.contentOrNull
                        if (status == "completed") {
                            val outText = extractRealtimeOutputText(resp).ifBlank { exchange.textBuffer.toString() }
                            val usageObj = resp["usage"] as? JsonObject
                            val usage = TokenUsage(
                                inputTokens = usageObj?.get("input_tokens")?.jsonPrimitive?.intOrNull ?: 0,
                                outputTokens = usageObj?.get("output_tokens")?.jsonPrimitive?.intOrNull ?: 0
                            )
                            exchange.deferred.complete(outText to usage)
                        } else {
                            exchange.deferred.completeExceptionally(IOException("Realtime status=$status"))
                        }
                    }
                }
                "error" -> {
                    val msg = (evt["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: "Realtime error"
                    exchange.deferred.completeExceptionally(IOException(msg))
                }
            }
        }
    }

    private fun extractRealtimeOutputText(resp: JsonObject): String {
        val sb = StringBuilder()
        resp["output"]?.jsonArray?.forEach { item ->
            (item as? JsonObject)?.get("content")?.jsonArray?.forEach { part ->
                val p = part as? JsonObject ?: return@forEach
                if (p["type"]?.jsonPrimitive?.contentOrNull == "output_text") {
                    sb.append(p["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                }
            }
        }
        return sb.toString().trim()
    }

    fun close() {
        synchronized(wsLock) {
            activeSocket?.cancel()
            activeSocket = null
            uploadedScreenId = null
            uploadedPartialId = null
        }
    }

    companion object {
        private const val TAG = "SkydiveRealtimePrewarm"
    }
}
