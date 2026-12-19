package com.skydive.fold.core.llm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Pure request/response adapters for OpenAI-compatible and Anthropic APIs.
 * Network I/O stays in the client classes so these helpers are unit-testable.
 */
object ProviderAdapters {

    fun openAiChatCompletionsUrl(baseUrl: String): String {
        val root = baseUrl.trim().trimEnd('/')
        return if (root.endsWith("/chat/completions")) root else "$root/chat/completions"
    }

    fun anthropicMessagesUrl(baseUrl: String): String {
        val root = baseUrl.trim().trimEnd('/')
        return when {
            root.endsWith("/v1/messages") -> root
            root.endsWith("/v1") -> "$root/messages"
            else -> "$root/v1/messages"
        }
    }

    fun buildOpenAiRequest(
        model: String,
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64Jpeg: String?
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("temperature", 0.2)
        put("max_tokens", 4096)
        putJsonArray("messages") {
            add(buildJsonObject {
                put("role", "system")
                put("content", systemPrompt)
            })
            add(buildJsonObject {
                put("role", "user")
                if (screenshotBase64Jpeg.isNullOrBlank()) {
                    put("content", userPrompt)
                } else {
                    putJsonArray("content") {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", userPrompt)
                        })
                        add(buildJsonObject {
                            put("type", "image_url")
                            putJsonObject("image_url") {
                                put("url", "data:image/jpeg;base64,$screenshotBase64Jpeg")
                            }
                        })
                    }
                }
            })
        }
        putJsonArray("tools") {
            add(actionToolOpenAi())
        }
        put("tool_choice", "auto")
    }

    fun buildAnthropicRequest(
        model: String,
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64Jpeg: String?
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("max_tokens", 4096)
        put("temperature", 0.2)
        put("system", systemPrompt)
        putJsonArray("messages") {
            add(buildJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", userPrompt)
                    })
                    if (!screenshotBase64Jpeg.isNullOrBlank()) {
                        add(buildJsonObject {
                            put("type", "image")
                            putJsonObject("source") {
                                put("type", "base64")
                                put("media_type", "image/jpeg")
                                put("data", screenshotBase64Jpeg)
                            }
                        })
                    }
                }
            })
        }
        putJsonArray("tools") {
            add(actionToolAnthropic())
        }
    }

    fun extractOpenAiText(rawBody: String): String {
        val root = LlmJsonParser.json.parseToJsonElement(rawBody).jsonObject
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: return ""
        val message = choice["message"]?.jsonObject ?: return ""
        val toolCalls = message["tool_calls"] as? JsonArray
        val toolArgs = toolCalls
            ?.firstOrNull()
            ?.jsonObject
            ?.get("function")
            ?.jsonObject
            ?.get("arguments")
            ?.jsonPrimitive
            ?.contentOrNull
        if (!toolArgs.isNullOrBlank()) return toolArgs
        return message["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
    }

    fun extractAnthropicText(rawBody: String): String {
        val root = LlmJsonParser.json.parseToJsonElement(rawBody).jsonObject
        val content = root["content"]?.jsonArray ?: return ""
        for (block in content) {
            val obj = block.jsonObject
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "tool_use" -> {
                    val input = obj["input"]
                    if (input != null) return input.toString()
                }
                "text" -> {
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull
                    if (!text.isNullOrBlank()) return text
                }
            }
        }
        return ""
    }

    fun openAiAuthHeaders(apiKey: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer $apiKey",
        "Content-Type" to "application/json"
    )

    fun anthropicAuthHeaders(apiKey: String): Map<String, String> = mapOf(
        "x-api-key" to apiKey,
        "anthropic-version" to "2023-06-01",
        "Content-Type" to "application/json"
    )

    private fun actionToolOpenAi(): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", "android_action")
            put("description", "Return the next Android UI action as a JSON object.")
            put("parameters", actionSchema())
        }
    }

    private fun actionToolAnthropic(): JsonObject = buildJsonObject {
        put("name", "android_action")
        put("description", "Return the next Android UI action as a JSON object.")
        put("input_schema", actionSchema())
    }

    private fun actionSchema(): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("thought") { put("type", "string") }
            putJsonObject("action") { put("type", "string") }
            putJsonObject("som_id") { put("type", "integer") }
            putJsonObject("target_text") { put("type", "string") }
            putJsonObject("x") { put("type", "integer") }
            putJsonObject("y") { put("type", "integer") }
            putJsonObject("text") { put("type", "string") }
            putJsonObject("instruction") { put("type", "string") }
            putJsonObject("answer") { put("type", "string") }
        }
        putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("action")) }
    }
}
