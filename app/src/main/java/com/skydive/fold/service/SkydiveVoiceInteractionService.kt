package com.skydive.fold.service

import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.Log
import com.skydive.fold.SkydiveApp

/**
 * Registers Skydive Fold as an official Android Digital Assistant app (Settings -> Default apps -> Digital assistant app).
 * Lets the user summon Skydive Live via long-press Power / corner swipe gesture with 0% standby battery drain!
 */
class SkydiveVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        Log.d("SkydiveAssist", "SkydiveVoiceInteractionService ready as Android Default Assistant")
    }
}

class SkydiveVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return SkydiveVoiceSession(this)
    }
}

class SkydiveVoiceSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        Log.d("SkydiveAssist", "Summoned via Android Digital Assistant gesture!")
        triggerSkydiveSummon()
        // Finish immediately so the transparent VoiceInteractionSession window never leaks
        finish()
    }
}

/**
 * Shared instant summon logic used by:
 * 1. Android Default Assistant gesture (long-press Power / swipe corner)
 * 2. Samsung Side Button 2x press ("Skydive Live" shortcut)
 * 3. Quick Settings Tile
 * 4. Local Wake Word ("Hai Sky")
 */
fun triggerSkydiveSummon(initialCommand: String? = null) {
    val app = SkydiveApp.instance
    val cfg = app.configStore.config.value

    // Ensure the floating Orb is visible
    SkydiveAccessibilityService.instance?.showOrbOverlay()

    val cleanCmd = initialCommand?.trim().orEmpty()
    Log.d(
        "SkydiveAssist",
        "triggerSkydiveSummon: liveReady=${cfg.hasGeminiLiveReady} a11y=${SkydiveAccessibilityService.isConnected.value} cmd='$cleanCmd'"
    )

    if (cfg.hasGeminiLiveReady && SkydiveAccessibilityService.isConnected.value) {
        val live = app.liveEngine
        if (live.state.value.isActive) {
            if (cleanCmd.isNotBlank()) {
                live.sendUserText(cleanCmd)
            } else {
                live.stopSession("Toggle summon")
            }
        } else {
            app.voiceController.stopHandsFree()
            val proj = app.mediaProjectionEngine
            if (cfg.enableMediaProjectionVision && !proj.isActive.value && !proj.sessionDeclinedByUser) {
                app.startActivity(
                    com.skydive.fold.MediaProjectionPermissionActivity.createIntent(
                        context = app,
                        startLiveAfter = true,
                        enableMic = true,
                        initialPrompt = cleanCmd.ifBlank { null }
                    )
                )
            } else {
                live.startSession(enableMic = true, initialTextPrompt = cleanCmd.ifBlank { null })
            }
        }
    } else if (cleanCmd.isNotBlank()) {
        app.orchestrator.submitCommand(cleanCmd)
    } else if (SkydiveAccessibilityService.isConnected.value) {
        val voice = app.voiceController
        if (voice.handsFreeEnabled.value) {
            voice.stopHandsFree()
        } else {
            voice.startHandsFree(
                languageTag = cfg.speechLanguage,
                onPartial = { p -> app.orchestrator.updateLiveTranscript(p, isListening = true) },
                onFinalResult = { spoken ->
                    app.orchestrator.updateLiveTranscript(spoken, isListening = false)
                    app.orchestrator.submitCommand(spoken)
                },
                onFatalError = { err -> app.orchestrator.stop(err) }
            )
        }
    }
}
