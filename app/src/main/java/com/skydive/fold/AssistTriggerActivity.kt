package com.skydive.fold

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.skydive.fold.service.SkydiveAccessibilityService
import com.skydive.fold.service.triggerSkydiveSummon

/**
 * Zero-UI transparent instant trigger Activity:
 * - Handles ACTION_ASSIST / ACTION_VOICE_COMMAND
 * - Exposed via "Skydive Live" launcher alias for Samsung One UI 8 Side Button (2x Power press)!
 * Starts Skydive Live directly over whatever app you are currently using and exits immediately.
 */
class AssistTriggerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (handleDebugIntentIfPresent(intent)) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return
        }
        val allowedActions = setOf(
            Intent.ACTION_ASSIST,
            Intent.ACTION_VOICE_COMMAND,
            Intent.ACTION_MAIN,
            null
        )
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isDeviceLocked = keyguard?.isKeyguardLocked == true
        if (intent?.action !in allowedActions || isDeviceLocked) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return
        }
        if (!SkydiveAccessibilityService.isConnected.value) {
            // Accessibility isn't on yet -> open MainActivity so user can enable it
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            )
        } else {
            triggerSkydiveSummon()
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDebugIntentIfPresent(intent)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun handleDebugIntentIfPresent(intent: Intent?): Boolean {
        if (!BuildConfig.DEBUG || intent == null) return false
        if (intent.getBooleanExtra("test_live_stop", false)) {
            SkydiveApp.instance.liveEngine.stopSession("Debug stop")
            SkydiveApp.instance.orchestrator.stop("")
            return true
        }
        val livePrompt = intent.getStringExtra("test_live_prompt")?.trim().orEmpty()
        if (livePrompt.isNotBlank()) {
            if (SkydiveAccessibilityService.isConnected.value && !SkydiveAccessibilityService.isOverlayVisible.value) {
                SkydiveAccessibilityService.toggleOverlay()
            }
            val engine = SkydiveApp.instance.liveEngine
            if (engine.state.value.isActive) {
                engine.sendUserText(livePrompt)
            } else {
                engine.startSession(enableMic = false, initialTextPrompt = livePrompt)
            }
            return true
        }
        val cmd = intent.getStringExtra("test_command")?.trim().orEmpty()
        if (cmd.isNotBlank()) {
            if (SkydiveAccessibilityService.isConnected.value && !SkydiveAccessibilityService.isOverlayVisible.value) {
                SkydiveAccessibilityService.toggleOverlay()
            }
            SkydiveApp.instance.orchestrator.submitCommand(cmd)
            return true
        }
        return false
    }
}
