package com.skydive.fold.core.live

/**
 * Wake-word Live sessions share the screen without a MediaProjection consent dialog.
 * Accessibility screenshots are the zero-prompt fallback and stay near 1 frame per second.
 */
object WakeWordScreenSharePolicy {
    const val ACCESSIBILITY_FRAME_INTERVAL_MS = 1_050L

    fun shouldPromptForMediaProjection(
        handsFreeWakeWord: Boolean,
        mediaProjectionActive: Boolean,
        mediaProjectionVisionEnabled: Boolean
    ): Boolean {
        if (!mediaProjectionVisionEnabled || mediaProjectionActive) return false
        return !handsFreeWakeWord
    }

    fun shouldCaptureScreenFrames(
        handsFreeWakeWord: Boolean,
        autoShareOnWakeWord: Boolean,
        mediaProjectionActive: Boolean
    ): Boolean {
        if (mediaProjectionActive) return true
        if (!handsFreeWakeWord) return true
        return autoShareOnWakeWord
    }
}
