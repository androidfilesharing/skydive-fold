package com.skydive.fold

import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.config.CloudProvider
import com.skydive.fold.core.config.isRetiredGeminiModel
import com.skydive.fold.core.fold.DisplayGeometry
import com.skydive.fold.core.fold.FoldPosture
import com.skydive.fold.core.live.LiveSpeechPolicy
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.memory.ThreeTierMemoryManager
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Skydive Fold 3.0 Architecture Verification Suite:
 * Verifies Split-Brain routing, dead 404 model migration, perceptual canvas fingerprints,
 * Step-1 no-op stuck detection, relaxed intelligent guardrails, and Voice Shell task-cancel vs session-stop!
 */
class Skydive30ArchitectureVerificationTest {

    @Test
    fun splitBrainRoutingAndRetiredGeminiMigrationVerified() {
        // Default Gemini REST model must be active gemini-3.5-flash-lite (NOT dead 404 gemini-2.5-flash!)
        assertEquals("gemini-3.5-flash-lite", CloudProvider.GEMINI.defaultModel)
        assertTrue(isRetiredGeminiModel("gemini-2.5-flash"))
        assertTrue(isRetiredGeminiModel("models/gemini-2.5-flash-lite"))
        assertFalse(isRetiredGeminiModel("gemini-3.5-flash-lite"))
        assertFalse(isRetiredGeminiModel("gemini-3.8-flash"))

        // Auto-heals saved retired custom model transparently
        val retiredCfg = AgentConfig(
            cloudProvider = CloudProvider.GEMINI,
            geminiApiKey = "AIzaTestKey1234567890",
            customModelId = "gemini-2.5-flash"
        )
        assertEquals("gemini-3.5-flash-lite", retiredCfg.resolvedModelFor(CloudProvider.GEMINI))
        assertEquals(CloudProvider.GEMINI, retiredCfg.effectiveAutonomousProvider)

        // Split-Brain: Gemini Key + Z.ai GLM-5.4 Key -> automatically routes Autonomous Brain to GLM-5.4!
        val splitBrainCfg = AgentConfig(
            cloudProvider = CloudProvider.GEMINI,
            geminiApiKey = "AIzaTestKey1234567890",
            glmApiKey = "0123456789abcdef0123456789abcdef.secretToken",
            preferGlmForAutonomousBrain = true
        )
        assertEquals(CloudProvider.ZAI_GLM, splitBrainCfg.effectiveAutonomousProvider)
        assertTrue(splitBrainCfg.hasGeminiLiveReady)

        // Turning off Split-Brain keeps Gemini primary
        val unifiedGeminiCfg = splitBrainCfg.copy(preferGlmForAutonomousBrain = false)
        assertEquals(CloudProvider.GEMINI, unifiedGeminiCfg.effectiveAutonomousProvider)
    }

    @Test
    fun perceptualCanvasFingerprintAndStepOneNoOpDetectionVerified() {
        val geom = DisplayGeometry(1968, 2184, 420, FoldPosture.MAIN_UNFOLDED)
        // Custom canvas (IG Story / TikTok / Game) with 0 A11y nodes: perceptual dHash differentiates visual changes!
        val frameA = ScreenSnapshot("com.instagram.android", emptyList(), geom, visualPixelHash = "a1b2c3d4e5f60708")
        val frameB = ScreenSnapshot("com.instagram.android", emptyList(), geom, visualPixelHash = "f0e1d2c3b4a59687")
        assertNotEquals(
            "Different visual pixel hashes on empty canvas MUST produce distinct fingerprints!",
            frameA.stateFingerprint,
            frameB.stateFingerprint
        )

        // Step-1 No-Op Detection: comparing beforeFingerprint vs newFingerprint catches stuck immediately on Step 1!
        val mem = ThreeTierMemoryManager(db = null)
        mem.startNewTask("Ubah filter story ke vintage")
        mem.recordStep(
            tier = ExecutionTier.CLOUD_FRONTIER,
            actionSummary = "tap_xy(500,500)",
            outcome = "OK",
            latencyMs = 950L,
            newFingerprint = frameA.stateFingerprint,
            beforeFingerprint = frameA.stateFingerprint,
            thought = "Tap vintage filter",
            packageName = "com.instagram.android"
        )
        assertEquals("Step 1 no-op MUST immediately increment unchangedStateStreak to 1!", 1, mem.working.value.unchangedStateStreak)

        mem.recordStep(
            tier = ExecutionTier.CLOUD_FRONTIER,
            actionSummary = "tap_xy(500,500)",
            outcome = "OK",
            latencyMs = 1100L,
            newFingerprint = frameA.stateFingerprint,
            beforeFingerprint = frameA.stateFingerprint,
            thought = "Retry vintage filter",
            packageName = "com.instagram.android"
        )
        assertEquals("Step 2 no-op MUST trigger Loop Guard streak=2 (not Step 4!)", 2, mem.working.value.unchangedStateStreak)
        val prompt = mem.buildMemoryContextPrompt("com.instagram.android")
        assertTrue(prompt.contains("LOOP GUARD WARNING"))
        assertTrue(prompt.contains("[NO_CHANGE]"))
        assertTrue(prompt.contains("why: Retry vintage filter"))

        // Once screen actually changes, streak resets to 0
        mem.recordStep(
            tier = ExecutionTier.CLOUD_FRONTIER,
            actionSummary = "swipe(left)",
            outcome = "OK",
            latencyMs = 800L,
            newFingerprint = frameB.stateFingerprint,
            beforeFingerprint = frameA.stateFingerprint,
            packageName = "com.instagram.android"
        )
        assertEquals(0, mem.working.value.unchangedStateStreak)
    }

    @Test
    fun relaxedIntelligentGuardrailsAndVoiceTaskCancelSplitVerified() {
        // 1. Voice Task-Cancel vs Session-Stop split:
        //    Bare "stop", "batal", "cukup", "berhenti" cancel the active task WITHOUT killing Live WebSocket!
        assertTrue(LiveSpeechPolicy.parseCancelTaskCommand("stop"))
        assertTrue(LiveSpeechPolicy.parseCancelTaskCommand("batal"))
        assertTrue(LiveSpeechPolicy.parseCancelTaskCommand("cukup"))
        assertTrue(LiveSpeechPolicy.parseCancelTaskCommand("batalkan tugas ini"))
        assertNull("Bare 'stop' must NOT kill the Live WebSocket session!", LiveSpeechPolicy.parseStopListeningCommand("stop"))
        assertNull("Bare 'cukup' must NOT kill the Live WebSocket session!", LiveSpeechPolicy.parseStopListeningCommand("cukup"))
        //    Explicit session-end phrases still end Live session cleanly
        assertTrue(LiveSpeechPolicy.parseStopListeningCommand("berhenti mendengarkan") != null)
        assertTrue(LiveSpeechPolicy.parseStopListeningCommand("diam dulu 5 menit")?.snoozeMinutes == 5)
        assertTrue(LiveSpeechPolicy.parseStopListeningCommand("tutup sesi") != null)

        // 2. Sub-feature commands are NEVER killed as "pure app-open"
        assertFalse(LiveSpeechPolicy.isPureOpenAppUtterance("Buka GoFood di Gojek", "Gojek", "com.gojek.app"))
        assertFalse(LiveSpeechPolicy.isPureOpenAppUtterance("Buka Reels IG", "Instagram", "com.instagram.android"))
        assertFalse(LiveSpeechPolicy.isPureOpenAppUtterance("Buka album galeri", "Gallery", "com.sec.android.gallery3d"))
        assertFalse(LiveSpeechPolicy.isPureOpenAppUtterance("Buka alarm", "Clock", "com.sec.android.app.clockpackage"))
        //    Pure app-open still closes scope cleanly
        assertTrue(LiveSpeechPolicy.isPureOpenAppUtterance("Buka Instagram", "Instagram", "com.instagram.android"))
        assertTrue(LiveSpeechPolicy.isPureOpenAppUtterance("Puca Instagram", "Instagram", "com.instagram.android"))

        // 3. Relaxed creative & indirect typing authorization (still blocks bare "Buka Shopee" hallucinations!)
        assertFalse(LiveSpeechPolicy.isTypeOrSearchAuthorized("Coba buka Shopee sekarang", "casing samsung z fold 7"))
        assertFalse(LiveSpeechPolicy.isTypeOrSearchAuthorized("Buka Instagram", "story filter"))
        assertTrue(LiveSpeechPolicy.isTypeOrSearchAuthorized("Buka resep nasi goreng", "resep nasi goreng"))
        assertTrue(LiveSpeechPolicy.isTypeOrSearchAuthorized("Yang pertama di kiri", "caption liburan seru"))
        assertTrue(LiveSpeechPolicy.isTypeOrSearchAuthorized("Kasih tahu Budi aku telat 10 menit", "Budi aku telat 10 menit"))

        // 4. Multi-word natural app launches & unlisted apps are NEVER falsely blocked
        assertTrue(LiveSpeechPolicy.isOpenAppAuthorized("Buka cuaca hari ini", "Weather", "com.sec.android.daemonapp"))
        assertTrue(LiveSpeechPolicy.isOpenAppAuthorized("Hitung 25 kali 48", "Calculator", "com.sec.android.app.popupcalculator"))
        assertTrue(LiveSpeechPolicy.isOpenAppAuthorized("Yang oren", "Shopee", "com.shopee.id"))
        //    Clipped single-word nonsense still blocked
        assertFalse(LiveSpeechPolicy.isOpenAppAuthorized("Tobi", "Tokopedia", "com.tokopedia.tkpd"))

        // 5. Autonomous delegation & guidance tools MUST NOT be silenced
        assertFalse(LiveSpeechPolicy.isPureActionTool("delegate_autonomous_task"))
        assertFalse(LiveSpeechPolicy.isPureActionTool("steer_autonomous_task"))
        assertFalse(LiveSpeechPolicy.isPureActionTool("guide_highlight"))

        // 6. Auto-match English if user spoke English
        assertFalse(
            LiveSpeechPolicy.isForeignLanguageDrift(
                modelOutput = "Sure, I found three options on Shopee for you.",
                lastUserUtterance = "find the cheapest charger on shopee for me",
                preferredLanguageTag = "id-ID"
            )
        )

        // 7. Quiet HUD status bubble is treated as a silent pure action tool
        assertTrue(LiveSpeechPolicy.isPureActionTool("update_status_bubble"))

        // 8. "buka game 234" is recognized as a pure single-shot app launch (prevents 3x repeated open_app!)
        assertTrue(
            LiveSpeechPolicy.isPureOpenAppUtterance(
                userUtterance = "buka game 234",
                openedAppName = "2 3 4 Player Games",
                openedPackage = "com.MalyaWka.PartyGamesPALS"
            )
        )

        // 9. External deep_action guard hard-blocks out-of-nowhere Bidi audio hallucinations
        //    (e.g. web_search("best beginner books for digital marketing") during gameplay!)
        assertFalse(
            LiveSpeechPolicy.isExternalDeepActionAuthorized(
                userUtterance = "Aku sudah membuka dua kartu, sekarang giliranmu.",
                queryOrUri = "best beginner books for digital marketing"
            )
        )
        assertTrue(
            LiveSpeechPolicy.isExternalDeepActionAuthorized(
                userUtterance = "Cari di Google buku digital marketing terbaik untuk pemula",
                queryOrUri = "best beginner books for digital marketing"
            )
        )
    }

    @Test
    fun `MediaProjection 30 FPS dimensions and 12x12 spatial motion detector catch localized visual changes`() {
        // Z Fold 7 Cover screen (1080x2520) -> preserves 1080x2520 even dimensions
        val coverDims = com.skydive.fold.core.perception.MediaProjectionVisionEngine.computeCaptureDimensions(1080, 2520)
        assertEquals(1080, coverDims.first)
        assertEquals(2520, coverDims.second)

        // Z Fold 7 Unfolded 8.0" landscape screen (2184x1968) -> preserves landscape 1198x1080 (never portrait!)
        val unfoldedLandscape = com.skydive.fold.core.perception.MediaProjectionVisionEngine.computeCaptureDimensions(2184, 1968)
        assertTrue("Unfolded 2184x1968 must preserve width > height!", unfoldedLandscape.first > unfoldedLandscape.second)
        assertEquals(1080, unfoldedLandscape.second)

        // 12x12 (144-cell) Spatial Luminance Signature:
        // Static screen -> hasMeaningfulChange == false
        val baseCells = IntArray(144) { 120 }
        val sigA = com.skydive.fold.core.perception.VisualSignature144(baseCells, "abcd1234")
        val sameDiff = sigA.diffAgainst(sigA)
        assertFalse(sameDiff.hasMeaningfulChange)

        // Overlay exclusion mask: Sky's own Top-Center Orb (row 1, col 6) pulsing must NOT trigger motion!
        val orbPulseCells = baseCells.copyOf()
        val orbIdx = 1 * 12 + 6
        orbPulseCells[orbIdx] = 210
        val sigOrb = com.skydive.fold.core.perception.VisualSignature144(orbPulseCells, "abcd1234")
        val mask = BooleanArray(144).apply { this[orbIdx] = true }
        assertFalse("Sky's own masked Orb/HUD animation must NOT trigger false motion!", sigOrb.diffAgainst(sigA, mask).hasMeaningfulChange)

        // Single localized cell change outside mask (~0.7% of screen, e.g. corner turn highlight or element flip)
        val changedCells = baseCells.copyOf()
        val targetRow = 10
        val targetCol = 1
        changedCells[targetRow * 12 + targetCol] = 195 // +75 luminance delta in 1 localized cell
        val sigB = com.skydive.fold.core.perception.VisualSignature144(changedCells, "abcd1235")
        val localDiff = sigB.diffAgainst(sigA, mask)
        assertTrue("12x12 spatial tracker must detect a single localized cell change!", localDiff.hasMeaningfulChange)
        assertEquals(75, localDiff.maxCellDelta)
        assertEquals(1, localDiff.changedCellsCount)
        assertTrue(localDiff.toNormalizedRegionHint().contains("area ("))
    }
}
