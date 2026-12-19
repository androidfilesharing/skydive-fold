package com.skydive.fold

import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.llm.LlmProviderKind
import com.skydive.fold.core.llm.LocalGgufLifecycle
import com.skydive.fold.core.llm.LocalGgufLoadState
import com.skydive.fold.core.llm.LocalGgufPromptFormatter
import com.skydive.fold.core.llm.LocalGgufSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalGgufProviderTest {

    @Test
    fun ggufProviderNeedsNoApiKeyAndValidatesLocalSettings() {
        val missing = AgentConfig(provider = LlmProviderKind.ON_DEVICE_GGUF)
        assertTrue(missing.activeApiKey.isBlank())
        assertFalse(missing.hasCloudCredentials)
        assertFalse(missing.hasInferenceReady)
        assertTrue(LocalGgufSettings.validate(missing).any { it.contains(".gguf") })

        val ready = AgentConfig(
            provider = LlmProviderKind.ON_DEVICE_GGUF,
            localGgufModelPath = "/data/user/0/com.skydive.fold/files/gguf/selected-model.gguf",
            localGgufFileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
            localGgufSizeBytes = 1_900_000_000L
        )
        assertTrue(ready.hasInferenceReady)
        assertTrue(ready.hasLocalGgufReady)
        assertTrue(LocalGgufSettings.validate(ready).isEmpty())
        assertEquals("On-Device GGUF (Offline)", LlmProviderKind.ON_DEVICE_GGUF.label)

        val invalid = ready.copy(
            localContextSize = 128,
            localThreads = 0,
            localMaxTokens = 8,
            localTemperature = 3.0f,
            localGpuLayers = 200,
            localGgufFileName = "notes.txt"
        )
        val errors = LocalGgufSettings.validate(invalid)
        assertTrue(errors.size >= 5)

        val sanitized = LocalGgufSettings.sanitize(invalid)
        assertEquals(LocalGgufSettings.MIN_CONTEXT_SIZE, sanitized.localContextSize)
        assertEquals(LocalGgufSettings.MIN_THREADS, sanitized.localThreads)
        assertEquals(LocalGgufSettings.MIN_MAX_TOKENS, sanitized.localMaxTokens)
        assertEquals(LocalGgufSettings.MAX_TEMPERATURE, sanitized.localTemperature)
        assertEquals(LocalGgufSettings.MAX_GPU_LAYERS, sanitized.localGpuLayers)
    }

    @Test
    fun promptFormatterBuildsChatMlAndParsesToolCallJson() {
        val formatted = LocalGgufPromptFormatter.chatMl(
            "You are Sky.",
            "UI tree: [1] Settings"
        )
        assertTrue(formatted.contains("<|im_start|>system"))
        assertTrue(formatted.contains("<|im_start|>user"))
        assertTrue(formatted.contains("<|im_start|>assistant"))
        assertTrue(formatted.contains("single JSON object"))
        assertFalse(formatted.contains("AIza"))

        val localSystem = LocalGgufPromptFormatter.localSystemPrompt("Return JSON.")
        assertTrue(localSystem.contains("on-device"))
        assertTrue(localSystem.contains("UI tree"))

        val fenced = """
            ```json
            {"thought":"open settings","action":"tap","som_id":4,"target_text":"Settings"}
            ```
        """.trimIndent()
        val payload = LocalGgufPromptFormatter.parseActionJson(fenced)
        assertEquals("tap", payload.action)
        assertEquals(4, payload.som_id)
        assertEquals("Settings", payload.target_text)

        val truncated = LocalGgufPromptFormatter.truncateUserPrompt("x".repeat(200), 80)
        assertTrue(truncated.contains("[UI tree truncated]"))
        assertTrue(LocalGgufSettings.looksLikeGgufMagic(byteArrayOf(0x47, 0x47, 0x55, 0x46)))
        assertFalse(LocalGgufSettings.looksLikeGgufMagic(byteArrayOf(0x00, 0x01, 0x02, 0x03)))
        assertTrue(LocalGgufSettings.isGgufFileName("model.gguf"))
        assertFalse(LocalGgufSettings.isGgufFileName("../secret.gguf"))
    }

    @Test
    fun lifecycleTracksSelectionLoadUnloadAndErrors() {
        val lifecycle = LocalGgufLifecycle()
        assertEquals(LocalGgufLoadState.UNSELECTED, lifecycle.status.state)

        lifecycle.beginLoad()
        assertEquals(LocalGgufLoadState.ERROR, lifecycle.status.state)

        lifecycle.select("tiny.gguf", 42L)
        assertEquals(LocalGgufLoadState.SELECTED, lifecycle.status.state)
        assertEquals("tiny.gguf", lifecycle.status.fileName)
        assertEquals(42L, lifecycle.status.sizeBytes)

        lifecycle.beginLoad()
        assertEquals(LocalGgufLoadState.LOADING, lifecycle.status.state)

        lifecycle.markLoaded(gpuActive = false)
        assertTrue(lifecycle.status.isLoaded)
        assertEquals("Loaded on CPU", lifecycle.status.message)

        lifecycle.markUnloaded("Unloaded")
        assertEquals(LocalGgufLoadState.UNLOADED, lifecycle.status.state)
        assertFalse(lifecycle.status.isLoaded)

        lifecycle.markError("Could not load the GGUF model.")
        assertEquals(LocalGgufLoadState.ERROR, lifecycle.status.state)

        lifecycle.clear()
        assertEquals(LocalGgufLoadState.UNSELECTED, lifecycle.status.state)
        assertEquals("1.50 GB", LocalGgufSettings.formatSize((1.5 * 1024 * 1024 * 1024).toLong()))
    }
}
