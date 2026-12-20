package com.skydive.fold.core.llm

import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.routing.LlmActionPayload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Formats UI-tree action prompts for local GGUF models and extracts JSON actions.
 */
object LocalGgufPromptFormatter {
    const val ACTION_JSON_INSTRUCTION =
        "Return a single JSON object only. No markdown, no commentary. Use the action schema from the system prompt."

    fun chatMl(systemPrompt: String, userPrompt: String): String {
        return buildString {
            append("<|im_start|>system\n")
            append(systemPrompt.trim())
            append("\n")
            append(ACTION_JSON_INSTRUCTION)
            append("<|im_end|>\n<|im_start|>user\n")
            append(userPrompt.trim())
            append("<|im_end|>\n<|im_start|>assistant\n")
        }
    }

    fun compactSystemPrompt(mode: AgentMode): String {
        val modeRule = if (mode == AgentMode.GUIDANCE) {
            "Guidance mode: return {\"action\":\"guide\",\"index\":N,\"message\":\"...\"}."
        } else {
            "Action mode: do the user goal one step at a time."
        }
        return """
You are Sky, an on-device Android assistant. Use the UI tree as the source of truth. Do not request network access.
$modeRule
Reply with one JSON object only. No markdown. No thinking tags.
Examples:
{"action":"open_app","package_or_name":"YouTube"}
{"action":"tap","index":2}
{"action":"type","text":"..."}
{"action":"press_enter"}
{"action":"scroll","direction":"down"}
{"action":"back"}
{"action":"home"}
{"action":"done","message":"..."}
Use index from the UI tree for tap. After the goal is finished, return done.
        """.trimIndent()
    }

    fun localSystemPrompt(baseSystemPrompt: String): String {
        return buildString {
            append(compactSystemPrompt(AgentMode.ACTION))
            if (baseSystemPrompt.isNotBlank() && baseSystemPrompt.length < 400) {
                append("\n")
                append(baseSystemPrompt.trim())
            }
            append("\n")
            append("You are running fully on-device. Use the UI tree as the source of truth. ")
            append(ACTION_JSON_INSTRUCTION)
        }
    }

    fun truncateUserPrompt(userPrompt: String, maxChars: Int): String {
        if (userPrompt.length <= maxChars) return userPrompt
        val keep = (maxChars - 32).coerceAtLeast(64)
        return userPrompt.take(keep) + "\n[UI tree truncated]"
    }

    fun parseActionJson(raw: String): LlmActionPayload {
        val normalized = normalizeModelText(raw)
        val candidate = extractBalancedJson(normalized)
        if (candidate == null) {
            return LlmActionPayload(
                thought = "On-device model returned no action JSON",
                action = "error",
                answer = "On-device model returned no action JSON."
            )
        }
        val obj = runCatching { LlmJsonParser.json.parseToJsonElement(candidate).jsonObject }.getOrNull()
            ?: return LlmJsonParser.parseActionPayload(candidate)
        return payloadFromObject(unwrapToolCall(obj))
    }

    private fun normalizeModelText(raw: String): String {
        var text = raw.trim()
        text = text.replace(Regex("(?s)<think>.*?</think>"), " ")
        text = text.replace(Regex("(?s)<think>.*"), " ")
        val tool = Regex("(?s)<tool_call>\\s*(.*?)\\s*</tool_call>").find(text)
        if (tool != null) {
            text = tool.groupValues[1]
        }
        return text
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }

    private fun unwrapToolCall(obj: JsonObject): JsonObject {
        val name = obj.string("name") ?: obj.string("action")
        val arguments = obj["arguments"]
        if (name.isNullOrBlank() || arguments == null) return obj
        val argsObj = when (arguments) {
            is JsonObject -> arguments
            is JsonPrimitive -> runCatching {
                LlmJsonParser.json.parseToJsonElement(arguments.content).jsonObject
            }.getOrNull()
            else -> null
        } ?: return obj
        val merged = argsObj.toMutableMap()
        merged["action"] = JsonPrimitive(name)
        return JsonObject(merged)
    }

    private fun payloadFromObject(obj: JsonObject): LlmActionPayload {
        var action = obj.string("action").orEmpty().lowercase()
        var key = obj.string("key")
        if (action.isBlank()) {
            action = "error"
        }
        when (action) {
            "press_enter", "enter", "submit" -> {
                action = "press_key"
                key = "enter"
            }
            "back", "go_back", "press_back" -> {
                action = "key"
                key = "back"
            }
            "home", "go_home", "press_home", "navigate_home" -> {
                action = "key"
                key = "home"
            }
            "open", "launch", "start", "open_application", "launch_app", "start_app" -> {
                action = "open_app"
            }
            "scroll" -> action = "swipe"
        }
        val packageOrName = obj.string("package_or_name")
            ?: obj.string("app")
            ?: obj.string("app_name")
            ?: obj.string("appName")
        val packageName = obj.string("package_name")
            ?: obj.string("packageName")
            ?: obj.string("package")
            ?: packageOrName?.takeIf { it.contains('.') }
        val appName = obj.string("app_name")
            ?: obj.string("appName")
            ?: obj.string("app")
            ?: packageOrName?.takeUnless { it.contains('.') }
        val somId = obj.int("som_id") ?: obj.int("index") ?: obj.int("id")
        val answer = obj.string("answer") ?: obj.string("message")
        return LlmActionPayload(
            thought = obj.string("thought").orEmpty(),
            action = action,
            som_id = somId,
            target_text = obj.string("target_text"),
            x = obj.int("x"),
            y = obj.int("y"),
            text = obj.string("text"),
            submit = obj.bool("submit"),
            direction = obj.string("direction"),
            key = key,
            app_name = appName,
            package_name = packageName,
            instruction = obj.string("instruction") ?: answer,
            answer = answer,
            query = obj.string("query"),
            intent_kind = obj.string("intent_kind")
        )
    }

    private fun extractBalancedJson(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until text.length) {
            val ch = text[i]
            if (inString) {
                when {
                    escape -> escape = false
                    ch == '\\' -> escape = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? =
        this[key]?.jsonPrimitive?.intOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.jsonPrimitive?.booleanOrNull
}
