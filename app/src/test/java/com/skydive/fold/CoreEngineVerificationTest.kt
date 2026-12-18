package com.skydive.fold

import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.config.CloudProvider
import com.skydive.fold.core.fold.DisplayGeometry
import com.skydive.fold.core.fold.FoldDisplayManager
import com.skydive.fold.core.fold.FoldPosture
import com.skydive.fold.core.fold.OrbPositionPlanner
import com.skydive.fold.core.fold.PixelRect
import com.skydive.fold.core.live.LiveSpeechPolicy
import com.skydive.fold.core.llm.LlmJsonParser
import com.skydive.fold.core.llm.TokenUsage
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.memory.ThreeTierMemoryManager
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.RawAccessibilityElement
import com.skydive.fold.core.perception.UiTreePruner
import com.skydive.fold.core.routing.AgentOrchestrator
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
    fun zaiGlmEndpointSelectionAndAutoFallbackRouting() {
        val cfg = AgentConfig(
            cloudProvider = CloudProvider.GEMINI,
            geminiApiKey = "AIza-demo",
            glmApiKey = "zai-demo",
            glmEndpointMode = com.skydive.fold.core.config.GlmEndpointMode.ZAI_CODING,
            enableAutoFallback = true
        )
        assertEquals(CloudProvider.ZAI_GLM, cfg.secondaryFallbackProvider)
        assertEquals("https://api.z.ai/api/coding/paas/v4", cfg.glmBaseUrl)

        val cnCfg = cfg.copy(
            cloudProvider = CloudProvider.ZAI_GLM,
            glmEndpointMode = com.skydive.fold.core.config.GlmEndpointMode.BIGMODEL_CN
        )
        assertEquals("https://open.bigmodel.cn/api/paas/v4", cnCfg.activeBaseUrl)
        assertEquals(CloudProvider.GEMINI, cnCfg.secondaryFallbackProvider)
    }

    @Test
    fun configAutoHealsApiKeyMistakenlyPastedIntoCustomModelField() {
        val broken = AgentConfig(
            cloudProvider = CloudProvider.ZAI_GLM,
            glmApiKey = "real-key-1234567890.abcdef",
            customModelId = "c0ffee1234567890abcdef1234567890.XyZ12345"
        )
        assertTrue(broken.customModelLooksLikeKey)
        assertEquals(CloudProvider.ZAI_GLM.defaultModel, broken.activeModelId)

        val validCustom = broken.copy(customModelId = "glm-5.4-air")
        assertFalse(validCustom.customModelLooksLikeKey)
        assertEquals("glm-5.4-air", validCustom.activeModelId)
    }

    @Test
    fun pureKnowledgeFastTrackDistinguishesQaFromUiCommands() {
        assertTrue(AgentOrchestrator.isPureKnowledgeQuestion("jelaskan singkat bedanya ram lpddr5 dan lpddr5x"))
        assertTrue(AgentOrchestrator.isPureKnowledgeQuestion("apa itu vulkan api pada android"))
        assertTrue(AgentOrchestrator.isPureKnowledgeQuestion("terjemahkan good morning ke bahasa jepang"))

        assertFalse(AgentOrchestrator.isPureKnowledgeQuestion("buka instagram lalu cari akun openai"))
        assertFalse(AgentOrchestrator.isPureKnowledgeQuestion("mainkan lagu teratas di spotify"))
        assertFalse(AgentOrchestrator.isPureKnowledgeQuestion("jelaskan apa yang ada di layar ini"))
        assertFalse(AgentOrchestrator.isPureKnowledgeQuestion("buka kalkulator hitung 150000 kali 15"))
        assertFalse(AgentOrchestrator.isPureKnowledgeQuestion("buka tokopedia cari casing samsung z fold 7 yang paling murah"))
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
    fun persistentSessionMemoryAndMidTaskSteeringWorkAcrossTurns() {
        val memory = ThreeTierMemoryManager(db = null)
        memory.startNewTask("Ambil foto lalu buka Instagram Story")
        memory.recordConversationTurn("user", "Ambil foto lalu buka Instagram Story")
        memory.recordConversationTurn("assistant", "Foto sudah masuk Story, mau tambah stiker?")

        // Next follow-up turn remembers the previous conversation in the same active session!
        memory.startNewTask("Tambah stiker bintang di atas kepalaku")
        memory.recordConversationTurn("user", "Tambah stiker bintang di atas kepalaku")
        memory.injectMidTaskSteering("Pakai stiker bintang warna pink ya")

        val prompt1 = memory.buildMemoryContextPrompt("com.instagram.android")
        assertTrue(prompt1.contains("Recent Conversation (Same Active Session)"))
        assertTrue(prompt1.contains("Ambil foto lalu buka Instagram Story"))
        assertTrue(prompt1.contains("LIVE USER STEERING OVERRIDE"))
        assertTrue(prompt1.contains("Pakai stiker bintang warna pink ya"))

        // Steering override is consumed cleanly on the next step
        val prompt2 = memory.buildMemoryContextPrompt("com.instagram.android")
        assertFalse(prompt2.contains("LIVE USER STEERING OVERRIDE"))
        assertTrue(prompt2.contains("Recent Conversation (Same Active Session)"))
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
}
