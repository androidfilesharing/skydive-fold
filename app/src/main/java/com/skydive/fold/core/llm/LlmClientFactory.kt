package com.skydive.fold.core.llm

import com.skydive.fold.core.config.AgentConfig

object LlmClientFactory {
    fun create(config: AgentConfig): LlmClient {
        return when (config.provider) {
            LlmProviderKind.GEMINI -> GeminiClient(
                baseUrl = config.activeBaseUrl,
                apiKey = config.activeApiKey,
                modelId = config.activeClassicModelId
            )
            LlmProviderKind.OPENAI_COMPATIBLE -> OpenAiCompatibleClient(
                baseUrl = config.activeBaseUrl,
                apiKey = config.activeApiKey,
                modelId = config.activeClassicModelId
            )
            LlmProviderKind.ANTHROPIC -> AnthropicClient(
                baseUrl = config.activeBaseUrl,
                apiKey = config.activeApiKey,
                modelId = config.activeClassicModelId
            )
            LlmProviderKind.ON_DEVICE_GGUF -> LocalGgufClient(config)
        }
    }

    suspend fun testConnection(config: AgentConfig): Pair<Boolean, String> {
        return when (config.provider) {
            LlmProviderKind.GEMINI -> GeminiClient(
                baseUrl = config.activeBaseUrl,
                apiKey = config.activeApiKey,
                modelId = config.activeClassicModelId
            ).testConnection()
            LlmProviderKind.OPENAI_COMPATIBLE -> OpenAiCompatibleClient(
                baseUrl = config.activeBaseUrl,
                apiKey = config.activeApiKey,
                modelId = config.activeClassicModelId
            ).testConnection()
            LlmProviderKind.ANTHROPIC -> AnthropicClient(
                baseUrl = config.activeBaseUrl,
                apiKey = config.activeApiKey,
                modelId = config.activeClassicModelId
            ).testConnection()
            LlmProviderKind.ON_DEVICE_GGUF -> LocalGgufClient(config).testConnection()
        }
    }
}
