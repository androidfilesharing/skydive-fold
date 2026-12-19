package com.skydive.fold.core.llm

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

    fun localSystemPrompt(baseSystemPrompt: String): String {
        return buildString {
            append(baseSystemPrompt.trim())
            append("\n\n")
            append("You are running fully on-device. Use the UI tree as the source of truth. ")
            append("Do not request network access. ")
            append(ACTION_JSON_INSTRUCTION)
        }
    }

    fun truncateUserPrompt(userPrompt: String, maxChars: Int): String {
        if (userPrompt.length <= maxChars) return userPrompt
        val keep = (maxChars - 32).coerceAtLeast(64)
        return userPrompt.take(keep) + "\n[UI tree truncated]"
    }

    fun parseActionJson(raw: String) = LlmJsonParser.parseActionPayload(raw)
}
