package com.skydive.fold

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.skydive.fold.service.MediaProjectionVisionService
import com.skydive.fold.service.SkydiveAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Zero-UI translucent Activity that requests Android's MediaProjection screen-capture consent
 * and optionally starts/resumes Skydive Live immediately once granted (or gracefully falls back
 * to Shizuku / Accessibility vision if dismissed!).
 */
class MediaProjectionPermissionActivity : ComponentActivity() {

    private var startLiveAfter: Boolean = false
    private var enableMicForLive: Boolean = true
    private var initialLivePrompt: String? = null

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val app = SkydiveApp.instance
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            MediaProjectionVisionService.startWithGrant(this, res.resultCode, res.data!!)
            lifecycleScope.launch {
                // Wait briefly (<350ms) so VirtualDisplay Frame #1 is hot before Live session starts!
                val deadline = System.currentTimeMillis() + 400L
                while (System.currentTimeMillis() < deadline && !app.mediaProjectionEngine.isActive.value) {
                    delay(35L)
                }
                maybeProceedToLive(app)
                finishQuietly()
            }
        } else {
            app.mediaProjectionEngine.sessionDeclinedByUser = true
            maybeProceedToLive(app)
            finishQuietly()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startLiveAfter = intent?.getBooleanExtra(EXTRA_START_LIVE_AFTER, false) == true
        enableMicForLive = intent?.getBooleanExtra(EXTRA_ENABLE_MIC, true) ?: true
        initialLivePrompt = intent?.getStringExtra(EXTRA_INITIAL_PROMPT)?.takeIf { it.isNotBlank() }

        val app = SkydiveApp.instance
        if (app.mediaProjectionEngine.isActive.value) {
            maybeProceedToLive(app)
            finishQuietly()
            return
        }

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mgr == null) {
            maybeProceedToLive(app)
            finishQuietly()
            return
        }

        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Request full default display capture cleanly so cross-app tasks & games work without re-prompting!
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
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_START_LIVE_AFTER = "extra_start_live_after"
        const val EXTRA_ENABLE_MIC = "extra_enable_mic"
        const val EXTRA_INITIAL_PROMPT = "extra_initial_prompt"

        fun createIntent(
            context: Context,
            startLiveAfter: Boolean = false,
            enableMic: Boolean = true,
            initialPrompt: String? = null
        ): Intent {
            return Intent(context, MediaProjectionPermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_START_LIVE_AFTER, startLiveAfter)
                putExtra(EXTRA_ENABLE_MIC, enableMic)
                if (!initialPrompt.isNullOrBlank()) {
                    putExtra(EXTRA_INITIAL_PROMPT, initialPrompt)
                }
            }
        }
    }
}
