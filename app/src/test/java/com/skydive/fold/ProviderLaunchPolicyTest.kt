package com.skydive.fold

import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.llm.LlmClientFactory
import com.skydive.fold.core.llm.LlmProviderKind
import com.skydive.fold.core.llm.LocalGgufClient
import com.skydive.fold.core.routing.ProviderLaunchPolicy
import com.skydive.fold.core.routing.SummonRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderLaunchPolicyTest {

    @Test
    fun orbSummonDoesNotRequireGeminiKeyForGgufOpenAiOrAnthropic() {
        val gguf = AgentConfig(
            provider = LlmProviderKind.ON_DEVICE_GGUF,
            geminiApiKey = "",
            localGgufModelPath = "/data/user/0/com.skydive.fold/files/gguf/selected-model.gguf",
            localGgufFileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
            localGgufSizeBytes = 1_900_000_000L
        )
        assertFalse(ProviderLaunchPolicy.requiresGeminiApiKey(gguf))
        assertEquals(SummonRoute.COMMAND_INPUT, ProviderLaunchPolicy.routeForSummon(gguf))
        assertTrue(ProviderLaunchPolicy.readinessStatus(gguf).contains("On-Device GGUF"))
        assertTrue(LlmClientFactory.create(gguf) is LocalGgufClient)

        val openai = AgentConfig(
            provider = LlmProviderKind.OPENAI_COMPATIBLE,
            geminiApiKey = "",
            openaiApiKey = "sk-test-openai"
        )
        assertFalse(ProviderLaunchPolicy.requiresGeminiApiKey(openai))
        assertEquals(SummonRoute.COMMAND_INPUT, ProviderLaunchPolicy.routeForSummon(openai))
        assertEquals("Ready · OpenAI-compatible", ProviderLaunchPolicy.readinessStatus(openai))

        val anthropic = AgentConfig(
            provider = LlmProviderKind.ANTHROPIC,
            geminiApiKey = "",
            anthropicApiKey = "sk-ant-test"
        )
        assertFalse(ProviderLaunchPolicy.requiresGeminiApiKey(anthropic))
        assertEquals(SummonRoute.COMMAND_INPUT, ProviderLaunchPolicy.routeForSummon(anthropic))
        assertEquals("Ready · Anthropic", ProviderLaunchPolicy.readinessStatus(anthropic))
    }

    @Test
    fun geminiStillRequiresItsOwnKeyAndMissingGgufAsksForAModel() {
        val geminiMissing = AgentConfig(provider = LlmProviderKind.GEMINI, geminiApiKey = "")
        assertTrue(ProviderLaunchPolicy.requiresGeminiApiKey(geminiMissing))
        assertEquals(SummonRoute.BLOCKED_GEMINI_KEY, ProviderLaunchPolicy.routeForSummon(geminiMissing))

        val geminiReady = AgentConfig(provider = LlmProviderKind.GEMINI, geminiApiKey = "gemini-test-key")
        assertEquals(SummonRoute.GEMINI_LIVE, ProviderLaunchPolicy.routeForSummon(geminiReady))

        val ggufMissing = AgentConfig(provider = LlmProviderKind.ON_DEVICE_GGUF, geminiApiKey = "")
        assertEquals(SummonRoute.BLOCKED_GGUF_MODEL, ProviderLaunchPolicy.routeForSummon(ggufMissing))
        assertFalse(ProviderLaunchPolicy.blockedMessage(SummonRoute.BLOCKED_GGUF_MODEL, ggufMissing).contains("Gemini"))
    }
}
