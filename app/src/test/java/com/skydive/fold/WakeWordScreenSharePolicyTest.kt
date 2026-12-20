package com.skydive.fold

import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.live.GeminiLiveVoices
import com.skydive.fold.core.live.WakeWordScreenSharePolicy
import com.skydive.fold.core.llm.LlmProviderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordScreenSharePolicyTest {

    @Test
    fun wakeWordNeverPromptsForMediaProjectionAndDefaultsToAutoShare() {
        val defaults = AgentConfig()
        assertTrue(defaults.autoShareScreenOnWakeWord)

        assertFalse(
            WakeWordScreenSharePolicy.shouldPromptForMediaProjection(
                handsFreeWakeWord = true,
                mediaProjectionActive = false,
                mediaProjectionVisionEnabled = true
            )
        )
        assertFalse(
            WakeWordScreenSharePolicy.shouldPromptForMediaProjection(
                handsFreeWakeWord = true,
                mediaProjectionActive = true,
                mediaProjectionVisionEnabled = true
            )
        )
        assertTrue(
            WakeWordScreenSharePolicy.shouldPromptForMediaProjection(
                handsFreeWakeWord = false,
                mediaProjectionActive = false,
                mediaProjectionVisionEnabled = true
            )
        )
    }

    @Test
    fun wakeWordReusesMediaProjectionOrCapturesAccessibilityFramesWhenAutoShareIsOn() {
        assertTrue(
            WakeWordScreenSharePolicy.shouldCaptureScreenFrames(
                handsFreeWakeWord = true,
                autoShareOnWakeWord = true,
                mediaProjectionActive = false
            )
        )
        assertTrue(
            WakeWordScreenSharePolicy.shouldCaptureScreenFrames(
                handsFreeWakeWord = true,
                autoShareOnWakeWord = false,
                mediaProjectionActive = true
            )
        )
        assertFalse(
            WakeWordScreenSharePolicy.shouldCaptureScreenFrames(
                handsFreeWakeWord = true,
                autoShareOnWakeWord = false,
                mediaProjectionActive = false
            )
        )
        assertEquals(1_050L, WakeWordScreenSharePolicy.ACCESSIBILITY_FRAME_INTERVAL_MS)
    }

    @Test
    fun skyVoiceChipsKeepGeminiIdsAndShowEnglishLabels() {
        assertEquals("On-Device GGUF", LlmProviderKind.ON_DEVICE_GGUF.label)
        assertEquals(
            listOf("Aoede", "Puck", "Kore", "Fenrir"),
            GeminiLiveVoices.choices.map { it.id }
        )
        assertEquals(
            listOf("Warm", "Upbeat", "Clear", "Deep"),
            GeminiLiveVoices.choices.map { it.label }
        )
        assertEquals("Aoede", GeminiLiveVoices.idForStored("Warm"))
        assertEquals("Fenrir", GeminiLiveVoices.idForStored("Fenrir"))
    }
}
