package com.skydive.fold

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.skydive.fold.service.SkydiveAccessibilityService
import com.skydive.fold.service.SkydiveLiveForegroundService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Zero-UI translucent Activity that guarantees 1-tap Skydive Live activation from the Floating Orb
 * on ANY screen (Home, YouTube, WhatsApp, Games) under Android 14–16 (API 34–36):
 *
 * 1. Requests MediaProjection consent when requested, immediately starts `SkydiveLiveForegroundService`
 *    with `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION | FOREGROUND_SERVICE_TYPE_MICROPHONE`, and starts Live.
 * 2. Even if the user cancels MediaProjection OR uses `micOnlyTrampoline = true`, starts
 *    `SkydiveLiveForegroundService` with `FOREGROUND_SERVICE_TYPE_MICROPHONE` while foreground so
 *    Android 16 ALWAYS permits microphone capture outside MainActivity!
 */
class MediaProjectionPermissionActivity : ComponentActivity() {

    private var startLiveAfter: Boolean = false
    private var enableMicForLive: Boolean = true
    private var micOnlyTrampoline: Boolean = false
    private var initialLivePrompt: String? = null

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        _isAwaitingConsent.value = false
        val app = SkydiveApp.instance
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            SkydiveLiveForegroundService.startWithGrant(
                context = this,
                resultCode = res.resultCode,
                resultData = res.data!!,
                includeMic = enableMicForLive
            )
            lifecycleScope.launch {
                val deadline = System.currentTimeMillis() + 450L
                while (System.currentTimeMillis() < deadline && !app.mediaProjectionEngine.isActive.value) {
                    delay(35L)
                }
                maybeProceedToLive(app)
                finishQuietly()
            }
        } else {
            app.mediaProjectionEngine.sessionDeclinedByUser = true
            // STILL promote mic foreground service while this translucent Activity is foreground
            // so Live starts cleanly from the Orb using Android 14+ takeScreenshotOfWindow!
            if (startLiveAfter && enableMicForLive) {
                SkydiveLiveForegroundService.startMicOnly(this)
            }
            lifecycleScope.launch {
                delay(100L)
                maybeProceedToLive(app)
                finishQuietly()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        _isAwaitingConsent.value = true
        startLiveAfter = intent?.getBooleanExtra(EXTRA_START_LIVE_AFTER, false) == true
        enableMicForLive = intent?.getBooleanExtra(EXTRA_ENABLE_MIC, true) ?: true
        micOnlyTrampoline = intent?.getBooleanExtra(EXTRA_MIC_ONLY_TRAMPOLINE, false) == true
        initialLivePrompt = intent?.getStringExtra(EXTRA_INITIAL_PROMPT)?.takeIf { it.isNotBlank() }

        val app = SkydiveApp.instance

        // Fast 1-frame foreground trampoline when MediaProjection is already active or turned off
        if (micOnlyTrampoline || app.mediaProjectionEngine.isActive.value) {
            if (enableMicForLive) {
                SkydiveLiveForegroundService.startMicOnly(this)
            }
            lifecycleScope.launch {
                val deadline = System.currentTimeMillis() + 300L
                while (enableMicForLive && System.currentTimeMillis() < deadline && !SkydiveLiveForegroundService.hasMicCapability.value) {
                    delay(25L)
                }
                maybeProceedToLive(app)
                finishQuietly()
            }
            return
        }

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mgr == null) {
            if (startLiveAfter && enableMicForLive) {
                SkydiveLiveForegroundService.startMicOnly(this)
            }
            maybeProceedToLive(app)
            finishQuietly()
            return
        }

        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mgr.createScreenCaptureIntent(
                android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()
            )
        } else {
            mgr.createScreenCaptureIntent()
        }
        captureLauncher.launch(captureIntent)
    }

    private fun maybeProceedToLive(app: SkydiveApp) {
        if (!startLiveAfter) return
        if (SkydiveAccessibilityService.isConnected.value && !SkydiveAccessibilityService.isOverlayVisible.value) {
            SkydiveAccessibilityService.toggleOverlay()
        }
        if (!app.liveEngine.state.value.isActive) {
            app.liveEngine.startSession(enableMic = enableMicForLive, initialTextPrompt = initialLivePrompt)
        } else if (!initialLivePrompt.isNullOrBlank()) {
            app.liveEngine.sendUserText(initialLivePrompt!!)
        }
    }

    private fun finishQuietly() {
        _isAwaitingConsent.value = false
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        _isAwaitingConsent.value = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SkydivePermAct"
        private val _isAwaitingConsent = MutableStateFlow(false)
        val isAwaitingConsent: StateFlow<Boolean> = _isAwaitingConsent.asStateFlow()
        const val EXTRA_START_LIVE_AFTER = "extra_start_live_after"
        const val EXTRA_ENABLE_MIC = "extra_enable_mic"
        const val EXTRA_MIC_ONLY_TRAMPOLINE = "extra_mic_only_trampoline"
        const val EXTRA_INITIAL_PROMPT = "extra_initial_prompt"

        fun createIntent(
            context: Context,
            startLiveAfter: Boolean = false,
            enableMic: Boolean = true,
            micOnlyTrampoline: Boolean = false,
            initialPrompt: String? = null
        ): Intent {
            return Intent(context, MediaProjectionPermissionActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                putExtra(EXTRA_START_LIVE_AFTER, startLiveAfter)
                putExtra(EXTRA_ENABLE_MIC, enableMic)
                putExtra(EXTRA_MIC_ONLY_TRAMPOLINE, micOnlyTrampoline)
                if (!initialPrompt.isNullOrBlank()) {
                    putExtra(EXTRA_INITIAL_PROMPT, initialPrompt)
                }
            }
        }

        /**
         * Launches cleanly from ANY context (including background AccessibilityService Orb tap!)
         * using Android 14–16 BAL-allowed ActivityOptions + AccessibilityService context preference.
         */
        fun launchFromAnywhere(
            preferredContext: Context?,
            startLiveAfter: Boolean = true,
            enableMic: Boolean = true,
            micOnlyTrampoline: Boolean = false,
            initialPrompt: String? = null
        ): Boolean {
            val hostCtx = SkydiveAccessibilityService.instance
                ?: preferredContext
                ?: SkydiveApp.instance
            val intent = createIntent(
                context = hostCtx,
                startLiveAfter = startLiveAfter,
                enableMic = enableMic,
                micOnlyTrampoline = micOnlyTrampoline,
                initialPrompt = initialPrompt
            )
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val opts = ActivityOptions.makeBasic().apply {
                        if (Build.VERSION.SDK_INT >= 35) {
                            setPendingIntentBackgroundActivityStartMode(
                                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                            )
                        } else {
                            @Suppress("DEPRECATION")
                            setPendingIntentBackgroundActivityStartMode(
                                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                            )
                        }
                    }
                    _isAwaitingConsent.value = true
                    hostCtx.startActivity(intent, opts.toBundle())
                } else {
                    _isAwaitingConsent.value = true
                    hostCtx.startActivity(intent)
                }
                true
            }.onFailure { e ->
                _isAwaitingConsent.value = false
                Log.w(TAG, "launchFromAnywhere failed: ${e.message}")
            }.getOrDefault(false)
        }
    }
}
