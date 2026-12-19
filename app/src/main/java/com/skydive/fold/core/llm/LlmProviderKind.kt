package com.skydive.fold.core.llm

enum class LlmProviderKind(val label: String, val defaultBaseUrl: String, val defaultModel: String) {
    GEMINI(
        label = "Google Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "gemini-3.5-flash-lite"
    ),
    OPENAI_COMPATIBLE(
        label = "OpenAI-compatible",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4.1-mini"
    ),
    ANTHROPIC(
        label = "Anthropic",
        defaultBaseUrl = "https://api.anthropic.com",
        defaultModel = "claude-sonnet-4-5"
    ),
    ON_DEVICE_GGUF(
        label = "On-Device GGUF (Offline)",
        defaultBaseUrl = "",
        defaultModel = "local-gguf"
    )
}
