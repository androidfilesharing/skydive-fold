package com.skydive.fold

import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.fold.DisplayGeometry
import com.skydive.fold.core.fold.FoldDisplayManager
import com.skydive.fold.core.fold.FoldPosture
import com.skydive.fold.core.fold.OrbPositionPlanner
import com.skydive.fold.core.fold.PixelRect
import com.skydive.fold.core.live.LiveSpeechPolicy
import com.skydive.fold.core.live.LiveTurnActionTracker
import com.skydive.fold.core.llm.LlmJsonParser
import com.skydive.fold.core.llm.TokenUsage
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.memory.ThreeTierMemoryManager
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.RawAccessibilityElement
import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.UiNode
import com.skydive.fold.core.perception.UiTreePruner
import com.skydive.fold.core.routing.ActionRiskLevel
import com.skydive.fold.core.routing.AgentOrchestrator
import com.skydive.fold.core.routing.FastPathEngine
import com.skydive.fold.core.routing.LiveTargetLockOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreEngineVerificationTest {

    @Test
    fun zFold7DisplayPostureAndCoordinateNormalization() {
        val mgr = FoldDisplayManager()

        // Cover 6.5" (1080 x 2520 @ 420 dpi)
        mgr.updateMetrics(widthPx = 1080, heightPx = 2520, densityDpi = 420)
        assertEquals(FoldPosture.STANDARD, mgr.geometry.value.posture)
        mgr.updateMetrics(widthPx = 1080, heightPx = 2520, densityDpi = 420, hasFoldingFeature = true)
        assertEquals(FoldPosture.COVER_FOLDED, mgr.geometry.value.posture)
        val (nx, ny) = mgr.geometry.value.toNormalized(540, 1260)
        assertEquals(500, nx)
        assertEquals(500, ny)

        // Unfolded Main 8.0" (1968 x 2184 @ 420 dpi)
        mgr.updateMetrics(widthPx = 1968, heightPx = 2184, densityDpi = 420)
        assertEquals(FoldPosture.MAIN_UNFOLDED, mgr.geometry.value.posture)
        assertTrue(mgr.geometry.value.isExpandedScreen)
        val (px, py) = mgr.geometry.value.toPixels(500, 500)
        assertEquals(984f, px, 1.5f)
        assertEquals(1092f, py, 1.5f)
    }

    @Test
    fun uiTreePrunerRemovesNoiseAndDeduplicatesOverlaps() {
        val geom = DisplayGeometry(widthPx = 1080, heightPx = 2520, densityDpi = 420)
        val raw = listOf(
            // Full-screen empty wrapper -> must be dropped
            RawAccessibilityElement("", "", "", "android.widget.FrameLayout", false, false, false, false, false, true, true, NodeRect(0, 0, 1080, 2520)),
            // Invisible element -> must be dropped
            RawAccessibilityElement("Hidden", "", "", "android.widget.Button", true, false, false, false, false, false, true, NodeRect(20, 20, 200, 100)),
            // Overlapping clickable parent + inner text label -> merged into 1 clean node
            RawAccessibilityElement("", "", "btn_send", "android.widget.LinearLayout", true, false, false, false, false, true, true, NodeRect(800, 2200, 1020, 2340)),
            RawAccessibilityElement("Kirim", "", "", "android.widget.TextView", false, false, false, false, false, true, true, NodeRect(802, 2202, 1018, 2338))
        )

        val pruned = UiTreePruner.prune(raw, geom)
        assertEquals(1, pruned.size)
        assertEquals(1, pruned[0].somId)
        assertEquals("Kirim", pruned[0].text)
        assertTrue(pruned[0].isClickable)
    }

    @Test
    fun uiTreePrunerRescuesUnlabeledLynxSortIconsAndFilterChips() {
        val geom = DisplayGeometry(widthPx = 1968, heightPx = 2184, densityDpi = 420)
        val raw = listOf(
            // Native clickable tab above filter row
            RawAccessibilityElement("Toko", "Toko", "", "android.widget.FrameLayout", true, false, false, false, false, true, true, NodeRect(984, 205, 1952, 310), isLeaf = false),
            // Lynx custom-canvas Sort [↑↓] icon: clickable=false, text="", leaf ImageView 42x42
            RawAccessibilityElement("", "", "", "android.widget.ImageView", false, false, false, false, false, true, true, NodeRect(1774, 352, 1816, 394), isLeaf = true),
            // Lynx custom-canvas Filter chip: clickable=false, text="", leaf ViewGroup in top chrome
            RawAccessibilityElement("", "", "", "android.view.ViewGroup", false, false, false, false, false, true, true, NodeRect(32, 331, 243, 415), isLeaf = true),
            // Large decorative product thumbnail ImageView (must NOT be rescued)
            RawAccessibilityElement("", "", "", "android.widget.ImageView", false, false, false, false, false, true, true, NodeRect(16, 620, 960, 1560), isLeaf = true)
        )

        val pruned = UiTreePruner.prune(raw, geom)
        assertEquals(3, pruned.size)
        assertTrue(pruned.any { it.isVisualControl && it.role == "IconBtn" && it.boundsPx.centerX == 1795 })
        assertTrue(pruned.any { it.isVisualControl && it.boundsPx.left == 32 })
    }

    @Test
    fun threeTierMemoryStaysStrictlyBoundedOver35StepsAndDetectsLoops() {
        val memory = ThreeTierMemoryManager(db = null)
        memory.startNewTask("Bandingkan harga kopi di Tokopedia lalu rangkum")

        for (i in 1..35) {
            memory.recordStep(
                tier = ExecutionTier.CLOUD_FRONTIER,
                actionSummary = "Tap item #$i",
                outcome = "OK",
                latencyMs = 950L,
                newFingerprint = if (i >= 33) "STUCK_STATE" else "STATE_$i"
            )
        }

        val prompt = memory.buildMemoryContextPrompt("com.tokopedia.tkpd")
        // Context stays compact (< 2500 chars) even after 35 steps!
        assertTrue("Prompt length ${prompt.length} should stay bounded", prompt.length < 2500)
        assertTrue("Loop guard warning should trigger on stuck fingerprint", prompt.contains("LOOP GUARD WARNING"))
    }

    @Test
    fun llmJsonParserHandlesMarkdownFencesAndCostMath() {
        val raw = """
            ```json
            {"thought":"Ketuk tombol kirim","action":"tap","som_id":14,"sensitive":true}
            ```
        """.trimIndent()
        val parsed = LlmJsonParser.parseActionPayload(raw)
        assertEquals("tap", parsed.action)
        assertEquals(14, parsed.som_id)
        assertEquals(true, parsed.sensitive)

        val terraCost = LlmJsonParser.estimateCostUsd(
            modelId = "gpt-6.1-terra",
            usage = TokenUsage(inputTokens = 60_000, cachedInputTokens = 35_000, outputTokens = 3_000),
            isLocal = false
        )
        // 25k * $1/1M ($0.025) + 35k * $0.05/1M ($0.00175) + 3k * $5/1M ($0.015) = $0.04175
        assertEquals(0.04175, terraCost, 0.0005)

        val localCost = LlmJsonParser.estimateCostUsd(
            modelId = "sico-gui-4b",
            usage = TokenUsage(inputTokens = 50_000, outputTokens = 2_000),
            isLocal = true
        )
        assertEquals(0.0, localCost, 0.0)

        // GLM-5.4: $1.40 in / $0.26 cached / $4.40 out
        val glmCost = LlmJsonParser.estimateCostUsd(
            modelId = "glm-5.4",
            usage = TokenUsage(inputTokens = 60_000, cachedInputTokens = 35_000, outputTokens = 3_000),
            isLocal = false
        )
        // 25k * $1.40/1M ($0.035) + 35k * $0.26/1M ($0.0091) + 3k * $4.40/1M ($0.0132) = $0.0573
        assertEquals(0.0573, glmCost, 0.0005)
    }

    @Test
    fun pureGeminiConfigAutoHealsApiKeyMistakenlyPastedIntoCustomModelField() {
        val broken = AgentConfig(
            geminiApiKey = "AIzaRealKey1234567890",
            customGeminiModel = "AIzaMistakenlyPastedKey1234567890"
        )
        assertTrue(broken.customModelLooksLikeKey)
        assertEquals(AgentConfig.DEFAULT_CLASSIC_MODEL, broken.activeClassicModelId)

        val validCustom = broken.copy(customGeminiModel = "gemini-3.8-flash")
        assertFalse(validCustom.customModelLooksLikeKey)
        assertEquals("gemini-3.8-flash", validCustom.activeClassicModelId)
        assertTrue(validCustom.hasGeminiLiveReady)
        assertTrue(validCustom.enableLiveWebRtc)
    }

    @Test
    fun uiTreePrunerSkipsDecorativeIconInsideNativeClickableButton() {
        val geom = DisplayGeometry(widthPx = 1080, heightPx = 2520, densityDpi = 420)
        val raw = listOf(
            // Native clickable Spotify play button
            RawAccessibilityElement("", "Putar", "btn_play", "android.widget.FrameLayout", true, false, false, false, false, true, true, NodeRect(820, 1200, 980, 1360), isLeaf = false),
            // Inner decorative ImageView inside the play button (should NOT create a duplicate visual control!)
            RawAccessibilityElement("", "", "", "android.widget.ImageView", false, false, false, false, false, true, true, NodeRect(860, 1240, 940, 1320), isLeaf = true)
        )
        val pruned = UiTreePruner.prune(raw, geom)
        assertEquals(1, pruned.size)
        assertEquals("Putar", pruned[0].contentDescription)
        assertFalse(pruned[0].isVisualControl)
    }

    @Test
    fun llmJsonParserParsesDeviceControlToolPayloads() {
        val volRaw = """
            {"thought":"Naikkan volume media 3 tingkat","action":"device_control","control":"volume_up","value":3,"stream":"media"}
        """.trimIndent()
        val volParsed = LlmJsonParser.parseActionPayload(volRaw)
        assertEquals("device_control", volParsed.action)
        assertEquals("volume_up", volParsed.control)
        assertEquals(3, volParsed.value)
        assertEquals("media", volParsed.stream)

        val alarmRaw = """
            {"thought":"Pasang alarm kerja","action":"device_control","control":"set_alarm","value":6,"minutes":30,"text":"Kerja"}
        """.trimIndent()
        val alarmParsed = LlmJsonParser.parseActionPayload(alarmRaw)
        assertEquals("set_alarm", alarmParsed.control)
        assertEquals(6, alarmParsed.value)
        assertEquals(30, alarmParsed.minutes)
        assertEquals("Kerja", alarmParsed.text)
    }

    @Test
    fun privacyShieldDetectsAndRedactsPasswordsOtpsCardsAndApiKeys() {
        assertTrue(UiTreePruner.isSensitiveSecretText("rahasia123", isPassword = true))
        assertEquals("[REDACTED_PASSWORD]", UiTreePruner.sanitizeSensitiveText("rahasia123", isPassword = true))

        assertTrue(UiTreePruner.isSensitiveSecretText("Kode verifikasi OTP anda 849201", isPassword = false))
        assertTrue(UiTreePruner.sanitizeSensitiveText("Kode OTP 849201", false).contains("[REDACTED_OTP]"))

        assertTrue(UiTreePruner.isSensitiveSecretText("4111 2222 3333 4444", isPassword = false))
        assertEquals("[REDACTED_CARD]", UiTreePruner.sanitizeSensitiveText("4111 2222 3333 4444", false))

        assertTrue(UiTreePruner.isSensitiveSecretText("AIzaSyD-1234567890abcdefghijklmnop", isPassword = false))
        assertEquals("[REDACTED_KEY]", UiTreePruner.sanitizeSensitiveText("AIzaSyD-1234567890abcdefghijklmnop", false))

        // Normal Indonesian prices and UI labels must NEVER be falsely redacted
        assertFalse(UiTreePruner.isSensitiveSecretText("Rp 119.500", isPassword = false))
        assertFalse(UiTreePruner.isSensitiveSecretText("Kab. Kendal", isPassword = false))
        assertEquals("Rp 119.500", UiTreePruner.sanitizeSensitiveText("Rp 119.500", false))
    }

    @Test
    fun midTaskSteeringWorksWithoutOldSessionContamination() {
        val memory = ThreeTierMemoryManager(db = null)
        memory.startNewTask("Tambah stiker bintang di atas kepalaku")
        memory.injectMidTaskSteering("Pakai stiker bintang warna pink")

        val prompt1 = memory.buildMemoryContextPrompt("com.instagram.android")
        assertTrue(prompt1.contains("LIVE USER STEERING OVERRIDE"))
        assertTrue(prompt1.contains("Pakai stiker bintang warna pink"))
        assertFalse(prompt1.contains("Previous Sessions Digest"))

        // Steering override is consumed cleanly on the next step
        val prompt2 = memory.buildMemoryContextPrompt("com.instagram.android")
        assertFalse(prompt2.contains("LIVE USER STEERING OVERRIDE"))
    }

    @Test
    fun liveSpeechPolicySilencesRoutineActionsAndPreservesQuestionsAndErrors() {
        // Pure action commands -> SILENT (zero redundant "sudah digeser" / "Instagram terbuka")
        assertTrue(
            LiveSpeechPolicy.shouldSilencePostToolChatter(
                userUtterance = "geser ke bawah",
                executedTools = listOf("swipe_screen" to null),
                toolResults = listOf("Geser down -> OK.")
            )
        )
        assertTrue(
            LiveSpeechPolicy.shouldSilencePostToolChatter(
                userUtterance = "buka Instagram",
                executedTools = listOf("open_app" to null),
                toolResults = listOf("Buka Instagram -> Aplikasi dibuka.")
            )
        )
        assertTrue(
            LiveSpeechPolicy.shouldSilencePostToolChatter(
                userUtterance = "naikkan volume",
                executedTools = listOf("device_control" to "volume_up"),
                toolResults = listOf("Volume media naik ke 70%")
            )
        )
        assertTrue(
            LiveSpeechPolicy.shouldSilencePostToolChatter(
                userUtterance = "kembali",
                executedTools = listOf("system_key" to null),
                toolResults = listOf("Tombol BACK -> OK.")
            )
        )

        // Questions / status queries -> ALWAYS SPEAK!
        assertFalse(
            LiveSpeechPolicy.shouldSilencePostToolChatter(
                userUtterance = "baterai sisa berapa?",
                executedTools = listOf("device_control" to "get_battery"),
                toolResults = listOf("Baterai 81% · Sedang mengisi daya")
            )
        )
        assertFalse(
            LiveSpeechPolicy.shouldSilencePostToolChatter(
                userUtterance = "buka Instagram cek ada pesan baru nggak",
                executedTools = listOf("open_app" to null),
                toolResults = listOf("Buka Instagram -> Aplikasi dibuka.")
            )
        )
        assertFalse(
            LiveSpeechPolicy.shouldSilencePostToolChatter(
                userUtterance = "apa isi layar ini",
                executedTools = listOf("inspect_screen" to null),
                toolResults = listOf("App: com.instagram.android")
            )
        )

        // Sensitive confirmations or failed taps -> ALWAYS SPEAK!
        assertFalse(
            LiveSpeechPolicy.shouldSilencePostToolChatter(
                userUtterance = "klik beli sekarang",
                executedTools = listOf("tap_element" to null),
                toolResults = listOf("SENSITIVE_CONFIRMATION_REQUIRED: Tombol 'Beli Sekarang' bersifat sensitif")
            )
        )
        assertFalse(
            LiveSpeechPolicy.shouldSilencePostToolChatter(
                userUtterance = "ketuk tombol kirim",
                executedTools = listOf("tap_element" to null),
                toolResults = listOf("Elemen som_id=99 tidak ditemukan di layar saat ini.")
            )
        )

        // Important model clarification questions always bypass silence guard
        assertTrue(LiveSpeechPolicy.isImportantModelReply("Mau langsung diposting sekarang?"))
        assertFalse(LiveSpeechPolicy.isImportantModelReply("Sudah digeser ke bawah."))

        // Duplicate unprompted repeat guard: suppresses identical repeat without new user input,
        // but ALLOWS same answer if the user actually asked again!
        assertTrue(
            LiveSpeechPolicy.isDuplicateUnpromptedReply(
                currentReply = "Baterai 81%, memori tersisa 11 GB.",
                previousReply = "Baterai 81%, memori tersisa 11 GB.",
                elapsedSincePreviousMs = 3000L,
                hadNewUserInput = false
            )
        )
        assertTrue(
            LiveSpeechPolicy.isDuplicateUnpromptedReply(
                currentReply = "Baterai 81",
                previousReply = "Baterai 81%, memori tersisa 11 GB.",
                elapsedSincePreviousMs = 2000L,
                hadNewUserInput = false
            )
        )
        assertFalse(
            LiveSpeechPolicy.isDuplicateUnpromptedReply(
                currentReply = "Baterai 81%, memori tersisa 11 GB.",
                previousReply = "Baterai 81%, memori tersisa 11 GB.",
                elapsedSincePreviousMs = 3000L,
                hadNewUserInput = true
            )
        )
    }

    @Test
    fun orbPositionPlannerStaysTopCenterAndDodgesRealTopButtons() {
        val w = 1080
        val h = 2520
        val orb = 168
        val topSafe = 120
        val edge = 36

        // 1. Clear top area -> stays centered at Top-Center
        val clearSlot = OrbPositionPlanner.chooseBestSlot(w, h, orb, topSafe, edge, emptyList())
        assertEquals("top_center", clearSlot.name)
        assertEquals((w - orb) / 2, clearSlot.x)

        // 2. Giant full-screen RecyclerView/feed container must NOT cause false dodging!
        val feedContainer = listOf(PixelRect(0, 100, 1080, 2400))
        val feedSlot = OrbPositionPlanner.chooseBestSlot(w, h, orb, topSafe, edge, feedContainer)
        assertEquals("top_center", feedSlot.name)

        // 3. Real top-center search bar (e.g. Chrome/YouTube) -> automatically dodges to top_right
        val centerSearchBar = listOf(PixelRect(220, 125, 860, 250))
        val dodgedRight = OrbPositionPlanner.chooseBestSlot(w, h, orb, topSafe, edge, centerSearchBar)
        assertEquals("top_right", dodgedRight.name)

        // 4. Full top bar with buttons on left, center, and right -> dodges cleanly below TopAppBar (upper_right)
        val fullTopBar = listOf(
            PixelRect(20, 120, 180, 250),
            PixelRect(220, 120, 860, 250),
            PixelRect(890, 120, 1060, 250)
        )
        val dodgedBelow = OrbPositionPlanner.chooseBestSlot(w, h, orb, topSafe, edge, fullTopBar)
        assertEquals("upper_right", dodgedBelow.name)

        // 5. Upcoming AI tap directly under orb -> returns safe dodge slot away from tap
        val tapDodge = OrbPositionPlanner.chooseDodgeSlotForPoint(
            currentX = clearSlot.x,
            currentY = clearSlot.y,
            targetX = clearSlot.x + orb / 2,
            targetY = clearSlot.y + orb / 2,
            screenW = w,
            screenH = h,
            orbSizePx = orb,
            topSafeY = topSafe,
            edgeMarginPx = edge
        )
        assertNotNull(tapDodge)
        assertEquals("top_right", tapDodge!!.name)
    }

    @Test
    fun liveTurnActionTrackerPreventsCommandLoopsWhileAllowingExplicitMultiStep() {
        val tracker = LiveTurnActionTracker()
        val pkg = "com.shopee.id"

        // 1. Plain "scroll ke bawah" -> only 1 swipe allowed per user turn
        tracker.onUserSpeech("turn-1", "scroll ke bawah")
        assertTrue(tracker.checkAndRecord("swipe_screen", pkg, argKey = "down", nowMs = 1000L).allowed)
        assertFalse(tracker.checkAndRecord("swipe_screen", pkg, argKey = "down", nowMs = 1400L).allowed)

        // 2. New user turn resets limits; "kembali" -> only 1 back press allowed
        tracker.onUserSpeech("turn-2", "kembali")
        assertTrue(tracker.checkAndRecord("system_key", pkg, argKey = "back", nowMs = 2000L).allowed)
        assertFalse(tracker.checkAndRecord("system_key", pkg, argKey = "back", nowMs = 2400L).allowed)

        // 3. Explicit repeat count "kembali dua kali" -> allows 2, blocks 3rd
        tracker.onUserSpeech("turn-3", "kembali dua kali")
        assertTrue(tracker.checkAndRecord("system_key", pkg, argKey = "back", nowMs = 3000L).allowed)
        assertTrue(tracker.checkAndRecord("system_key", pkg, argKey = "back", nowMs = 3400L).allowed)
        assertFalse(tracker.checkAndRecord("system_key", pkg, argKey = "back", nowMs = 3800L).allowed)

        // 4. Explicit multi-scroll intent "cari paling murah" -> allows up to 4 swipes
        tracker.onUserSpeech("turn-4", "cari paling murah")
        repeat(4) { idx ->
            assertTrue(
                "Expected swipe #${idx + 1} to be allowed for multi-scroll intent",
                tracker.checkAndRecord("swipe_screen", pkg, argKey = "down", nowMs = 4000L + idx * 300L).allowed
            )
        }
        assertFalse(tracker.checkAndRecord("swipe_screen", pkg, argKey = "down", nowMs = 5500L).allowed)

        // 5. Same-spot tap_xy spam on same screen (e.g. (250, 583) then (250, 600)) is blocked
        tracker.onUserSpeech("turn-5", "flash sale itu pencet")
        assertTrue(tracker.checkAndRecord("tap_xy", pkg, xNorm = 250, yNorm = 583, nowMs = 6000L).allowed)
        assertFalse(tracker.checkAndRecord("tap_xy", pkg, xNorm = 250, yNorm = 600, nowMs = 6500L).allowed)

        // 6. Back-to-back inspect_screen within cooldown on same app is suppressed
        tracker.onUserSpeech("turn-6", "buka Shopee")
        assertTrue(tracker.checkAndRecord("open_app", pkg, argKey = "shopee", nowMs = 7000L).allowed)
        assertFalse(tracker.checkAndRecord("open_app", pkg, argKey = "shopee", nowMs = 7200L).allowed)
        assertTrue(tracker.checkAndRecord("inspect_screen", pkg, nowMs = 7400L).allowed)
        val cachedInspect = tracker.checkAndRecord("inspect_screen", pkg, nowMs = 8200L)
        assertFalse(cachedInspect.allowed)
        assertEquals("INSPECT_CACHED", cachedInspect.blockReason)
    }

    @Test
    fun liveTargetLockOnResolvesSendBtnSynonymsAndGuardsStaleInputTargets() {
        val backBtn = UiNode(
            somId = 2,
            contentDescription = "Kembali",
            role = "Button",
            isClickable = true,
            boundsPx = NodeRect(20, 90, 120, 190),
            boundsNorm = NodeRect(18, 35, 111, 75)
        )
        val productImageCard = UiNode(
            somId = 62,
            text = "Iphone 17 Air · Bandingkan",
            role = "Image",
            isClickable = true,
            isAggregatedCard = true,
            boundsPx = NodeRect(40, 400, 500, 900),
            boundsNorm = NodeRect(37, 158, 463, 357)
        )
        val composePlaceholder = UiNode(
            somId = 57,
            text = "Ketik pesan...",
            role = "Button",
            isClickable = true,
            boundsPx = NodeRect(120, 2260, 820, 2380),
            boundsNorm = NodeRect(111, 896, 759, 944)
        )
        val editBox = UiNode(
            somId = 58,
            text = "Apakah sinyalnya aman?",
            role = "Input",
            isClickable = true,
            isEditable = true,
            isFocused = true,
            boundsPx = NodeRect(120, 2260, 820, 2380),
            boundsNorm = NodeRect(111, 896, 759, 944)
        )
        val sendBtn = UiNode(
            somId = 49,
            viewId = "send_btn",
            role = "Button",
            isClickable = true,
            boundsPx = NodeRect(860, 2260, 1020, 2380),
            boundsNorm = NodeRect(796, 896, 944, 944)
        )
        val chatCtaBtn = UiNode(
            somId = 60,
            viewId = "buttonProductChatNow",
            role = "Button",
            isClickable = true,
            boundsPx = NodeRect(40, 2260, 260, 2380),
            boundsNorm = NodeRect(37, 896, 240, 944)
        )

        val nodes = listOf(backBtn, productImageCard, composePlaceholder, editBox, sendBtn, chatCtaBtn)

        // 1. "Kirim" must find "send_btn" via bilingual synonym + snake_case split
        val sendMatches = LiveTargetLockOn.findBestMatches(nodes, "Kirim")
        assertTrue(sendMatches.isNotEmpty())
        assertEquals(49, sendMatches.first().somId)

        // 2. Stale som_id=2 ("Kembali") must NEVER be accepted as compatible with target "Kirim"
        assertFalse(LiveTargetLockOn.isNodeCompatibleWithTarget(backBtn, "Kirim"))
        assertTrue(LiveTargetLockOn.isNodeCompatibleWithTarget(sendBtn, "Kirim"))

        // 3. Stale TypeText som_id=62 (product image) or "buttonProductChatNow" must NOT pass placeholder check
        assertFalse(LiveTargetLockOn.isComposeOrSearchPlaceholder(productImageCard))
        assertFalse(LiveTargetLockOn.isComposeOrSearchPlaceholder(chatCtaBtn))
        assertTrue(LiveTargetLockOn.isComposeOrSearchPlaceholder(editBox))
        assertTrue(LiveTargetLockOn.isComposeOrSearchPlaceholder(composePlaceholder))

        // 4. Same-row submit button detection finds "send_btn" even with underscore viewId
        val foundSubmit = LiveTargetLockOn.findSubmitButtonForInput(nodes, editBox.boundsPx)
        assertNotNull(foundSubmit)
        assertEquals(49, foundSubmit!!.somId)

        // 5. Text-still-unsent check accurately distinguishes unsent vs sent state
        assertTrue(LiveTargetLockOn.isTextStillPresentInInput(nodes, "Apakah sinyalnya aman?"))
        val clearedEditBox = editBox.copy(text = "")
        assertFalse(LiveTargetLockOn.isTextStillPresentInInput(listOf(clearedEditBox, sendBtn), "Apakah sinyalnya aman?"))
    }

    @Test
    fun searchSubmissionSuccessDiffersFromUnsentChatAndTrackerHandlesChunkedSpeech() {
        val geom = DisplayGeometry(widthPx = 1080, heightPx = 2520, densityDpi = 420)
        val topSearchBox = UiNode(
            somId = 2,
            text = "iPhone Air bekas",
            viewId = "search_bar",
            role = "Input",
            isEditable = true,
            boundsPx = NodeRect(80, 90, 820, 190),
            boundsNorm = NodeRect(74, 36, 759, 75)
        )
        val cariBtn = UiNode(
            somId = 3,
            text = "Cari",
            role = "Button",
            isClickable = true,
            boundsPx = NodeRect(850, 90, 1020, 190),
            boundsNorm = NodeRect(787, 36, 944, 75)
        )
        val preSearchSnap = ScreenSnapshot(
            packageName = "com.tokopedia.tkpd",
            nodes = listOf(
                topSearchBox,
                cariBtn,
                UiNode(10, text = "iPhone XR 128GB", role = "Card", isClickable = true, boundsPx = NodeRect(20, 300, 500, 900), boundsNorm = NodeRect(18, 119, 463, 357))
            ),
            geometry = geom,
            isKeyboardOpen = true
        )
        val postSearchSnap = ScreenSnapshot(
            packageName = "com.tokopedia.tkpd",
            nodes = listOf(
                topSearchBox,
                cariBtn,
                UiNode(10, text = "iPhone Air 256GB Bekas", role = "Card", isClickable = true, boundsPx = NodeRect(20, 300, 500, 900), boundsNorm = NodeRect(18, 119, 463, 357))
            ),
            geometry = geom,
            isKeyboardOpen = false
        )
        // Search keeps query inside top search bar, yet page content & keyboard changed -> true!
        assertTrue(LiveTargetLockOn.isSearchSubmissionSucceeded(preSearchSnap, postSearchSnap, cariBtn))

        // Unsent chat message next to send_btn must NOT be misclassified as submitted
        val chatEdit = UiNode(
            somId = 58,
            text = "Apakah sinyalnya aman?",
            role = "Input",
            isEditable = true,
            isFocused = true,
            boundsPx = NodeRect(120, 2260, 820, 2380),
            boundsNorm = NodeRect(111, 896, 759, 944)
        )
        val sendBtn = UiNode(
            somId = 49,
            viewId = "send_btn",
            role = "Button",
            isClickable = true,
            boundsPx = NodeRect(860, 2260, 1020, 2380),
            boundsNorm = NodeRect(796, 896, 944, 944)
        )
        val chatSnap = ScreenSnapshot("com.shopee.id", listOf(chatEdit, sendBtn), geom, isKeyboardOpen = true)
        assertFalse(LiveTargetLockOn.isSearchSubmissionSucceeded(chatSnap, chatSnap, sendBtn))

        // Chunked speech sharing same turnKey aggregates multi-step intent cleanly
        val tracker = LiveTurnActionTracker()
        tracker.onUserSpeech("ws_1", "scroll")
        tracker.onUserSpeech("ws_1", "3 kali")
        repeat(3) { i ->
            assertTrue("Expected swipe #${i + 1} allowed", tracker.checkAndRecord("swipe_screen", "com.tokopedia.tkpd", "down", nowMs = 100L + i).allowed)
        }
        assertFalse(tracker.checkAndRecord("swipe_screen", "com.tokopedia.tkpd", "down", nowMs = 200L).allowed)
    }

    @Test
    fun calculatorClearAndClockResetAvoidFalseHighRiskAndKeypadMultiTapWorks() {
        // Calculator "C (Hapus)" and Clock "Reset" must NOT trigger 30s HIGH_HARD_CONFIRM gates.
        assertEquals(
            ActionRiskLevel.NONE,
            FastPathEngine.classifyActionRisk(
                text = "C (Hapus)",
                viewId = "com.sec.android.app.popupcalculator:id/calc_keypad_btn_clear",
                packageName = "com.sec.android.app.popupcalculator"
            )
        )
        assertEquals(
            ActionRiskLevel.NONE,
            FastPathEngine.classifyActionRisk(
                text = "Reset",
                viewId = "com.sec.android.app.clockpackage:id/stopwatch_reset_button",
                packageName = "com.sec.android.app.clockpackage"
            )
        )

        // Keypad apps allow sequential repeated digits ("1" -> "+" -> "1" -> "0" -> "0") while regular apps still block consecutive accidental double taps.
        val tracker = LiveTurnActionTracker()
        tracker.onUserSpeech("t_calc", "hitung seratus tambah seratus")
        assertTrue(tracker.checkAndRecord("tap_element", "com.sec.android.app.popupcalculator", "id:btn_1").allowed)
        assertTrue(tracker.checkAndRecord("tap_element", "com.sec.android.app.popupcalculator", "id:btn_plus").allowed)
        assertTrue(tracker.checkAndRecord("tap_element", "com.sec.android.app.popupcalculator", "id:btn_1").allowed)
        assertTrue(tracker.checkAndRecord("tap_element", "com.sec.android.app.popupcalculator", "id:btn_0").allowed)
        assertTrue(tracker.checkAndRecord("tap_element", "com.sec.android.app.popupcalculator", "id:btn_0").allowed)

        tracker.onUserSpeech("t_shop", "chat penjual")
        assertTrue(tracker.checkAndRecord("tap_element", "com.shopee.id", "id:chat_btn").allowed)
        assertFalse(tracker.checkAndRecord("tap_element", "com.shopee.id", "id:chat_btn").allowed)
    }
}
