package com.skydive.fold

import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.fold.DisplayGeometry
import com.skydive.fold.core.llm.LlmClient
import com.skydive.fold.core.llm.LlmProviderKind
import com.skydive.fold.core.llm.LlmResponse
import com.skydive.fold.core.llm.LocalGgufBatchPlanner
import com.skydive.fold.core.llm.LocalGgufPromptFormatter
import com.skydive.fold.core.llm.LocalGgufSettings
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.memory.ThreeTierMemoryManager
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.UiNode
import com.skydive.fold.core.perception.UiTreePruner
import com.skydive.fold.core.routing.AgentAction
import com.skydive.fold.core.routing.AgentOrchestrator
import com.skydive.fold.core.routing.AgentPhase
import com.skydive.fold.core.routing.DeviceExecutorBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalGgufCommandPipelineTest {

    @Test
    fun promptChunkingAndCompactUiTreeStayInsideOnDeviceBudget() {
        val chunks = LocalGgufBatchPlanner.chunkSizes(tokenCount = 1300, nBatch = 512)
        assertEquals(listOf(512, 512, 276), chunks)
        assertTrue(chunks.all { it <= 512 })
        assertEquals(1300, chunks.sum())

        val kept = LocalGgufBatchPlanner.usablePromptTokens(
            promptTokens = 5000,
            maxTokens = 384,
            nCtx = 4096
        )
        assertTrue(kept < 5000)
        assertTrue(kept + 384 + 4 <= 4096)

        val nodes = (1..90).map { index ->
            UiNode(
                somId = index,
                text = "Item $index " + "label".repeat(12),
                role = if (index % 7 == 0) "EditText" else "Button",
                isClickable = index % 7 != 0,
                isEditable = index % 7 == 0,
                boundsPx = NodeRect(10, index * 20, 400, index * 20 + 18),
                boundsNorm = NodeRect(10, index * 10, 400, index * 10 + 18)
            )
        }
        val snapshot = ScreenSnapshot(
            packageName = "com.google.android.youtube",
            nodes = nodes,
            geometry = DisplayGeometry()
        )
        val compact = UiTreePruner.formatOnDevicePrompt(snapshot)
        assertTrue(compact.length <= LocalGgufSettings.ON_DEVICE_UI_CHAR_BUDGET)
        assertTrue(compact.lines().count { it.trimStart().startsWith("[") } <= LocalGgufSettings.ON_DEVICE_UI_ELEMENT_BUDGET)
        assertFalse(compact.contains("Item 90"))

        val system = LocalGgufPromptFormatter.compactSystemPrompt(AgentMode.ACTION)
        assertTrue(system.contains("\"action\":\"open_app\""))
        assertTrue(system.length < 1800)
        assertEquals(4, LocalGgufSettings.recommendedThreads(cores = 8))
        assertEquals(6, LocalGgufSettings.recommendedBatchThreads(cores = 8))
        assertEquals(4, LocalGgufSettings.recommendedThreads(cores = 4))
        assertEquals(6, LocalGgufSettings.recommendedThreads(cores = 12))
    }

    @Test
    fun parsesQwen3RawFencedThinkAndToolCallOutputs() {
        val raw = LocalGgufPromptFormatter.parseActionJson(
            """{"action":"open_app","package_or_name":"YouTube"}"""
        )
        assertEquals("open_app", raw.action)
        assertEquals("YouTube", raw.app_name)

        val fenced = LocalGgufPromptFormatter.parseActionJson(
            """
            ```json
            {"action":"tap","index":4,"target_text":"Search"}
            ```
            """.trimIndent()
        )
        assertEquals("tap", fenced.action)
        assertEquals(4, fenced.som_id)

        val thought = LocalGgufPromptFormatter.parseActionJson(
            """
            <think>
            The user wants YouTube. I should open it first.
            </think>
            {"action":"open_app","app":"YouTube"}
            """.trimIndent()
        )
        assertEquals("open_app", thought.action)
        assertEquals("YouTube", thought.app_name)

        val toolCall = LocalGgufPromptFormatter.parseActionJson(
            """
            <tool_call>
            {"name":"open_app","arguments":{"packageName":"com.google.android.youtube","app_name":"YouTube"}}
            </tool_call>
            """.trimIndent()
        )
        assertEquals("open_app", toolCall.action)
        assertEquals("YouTube", toolCall.app_name)
        assertEquals("com.google.android.youtube", toolCall.package_name)

        val prose = LocalGgufPromptFormatter.parseActionJson(
            """Sure. {"action":"type","text":"Kentucky ballistics","submit":true}"""
        )
        assertEquals("type", prose.action)
        assertEquals("Kentucky ballistics", prose.text)
        assertEquals(true, prose.submit)

        val missingAction = LocalGgufPromptFormatter.parseActionJson("""{"message":"Opening Settings"}""")
        assertEquals("error", missingAction.action)

        val openAlias = LocalGgufPromptFormatter.parseActionJson("""{"action":"open","app":"Settings"}""")
        assertEquals("open_app", openAlias.action)
        assertEquals("Settings", openAlias.app_name)

        val homeAlias = LocalGgufPromptFormatter.parseActionJson("""{"action":"go_home"}""")
        assertEquals("key", homeAlias.action)
        assertEquals("home", homeAlias.key)
    }

    @Test
    fun mockedYoutubeSearchDispatchesOpenTapTypeSubmitAndDone() = runBlocking {
        val bridge = ScriptedBridge()
        val client = ScriptedClient(
            listOf(
                """{"action":"open_app","package_or_name":"YouTube"}""",
                """{"action":"tap","index":2,"target_text":"Search"}""",
                """{"action":"type","text":"Kentucky ballistics"}""",
                """{"action":"press_enter"}""",
                """{"action":"done","message":"Searched YouTube for Kentucky ballistics"}"""
            )
        )
        val orchestrator = AgentOrchestrator.forLocalTest(
            config = ggufConfig(),
            memory = ThreeTierMemoryManager(),
            client = client
        )
        orchestrator.attachBridge(bridge)
        orchestrator.submitCommand("open YouTube and search for Kentucky ballistics")
        val finished = orchestrator.awaitIdleForTest(8_000L)

        assertTrue(finished)
        assertEquals(AgentPhase.DONE, orchestrator.uiState.value.phase)
        assertEquals(
            listOf("open_app:YouTube", "tap:2", "type:Kentucky ballistics", "press_key:enter"),
            bridge.executed
        )
        assertTrue(orchestrator.uiState.value.lastAnswer.contains("Kentucky ballistics"))
        assertFalse(orchestrator.uiState.value.statusHeadline.contains("Working", ignoreCase = true))
    }

    @Test
    fun unusableLocalOutputStillExecutesSimpleHomeAndOpenCommands() = runBlocking {
        val homeBridge = ScriptedBridge()
        val homeOrchestrator = AgentOrchestrator.forLocalTest(
            config = ggufConfig(),
            memory = ThreeTierMemoryManager(),
            client = ScriptedClient(listOf("""{"message":"Sure, going home."}"""))
        )
        homeOrchestrator.attachBridge(homeBridge)
        homeOrchestrator.submitCommand("go home")
        assertTrue(homeOrchestrator.awaitIdleForTest(4_000L))
        assertEquals(listOf("Home"), homeBridge.executed)
        assertEquals(AgentPhase.DONE, homeOrchestrator.uiState.value.phase)

        val openBridge = ScriptedBridge()
        val openOrchestrator = AgentOrchestrator.forLocalTest(
            config = ggufConfig(),
            memory = ThreeTierMemoryManager(),
            client = ScriptedClient(listOf("I will open Settings now."))
        )
        openOrchestrator.attachBridge(openBridge)
        openOrchestrator.submitCommand("open Settings")
        assertTrue(openOrchestrator.awaitIdleForTest(4_000L))
        assertTrue(openBridge.executed.any { it.contains("Settings", ignoreCase = true) })
        assertEquals(AgentPhase.DONE, openOrchestrator.uiState.value.phase)
    }

    @Test
    fun localGenerationTimeoutLeavesWorkingAndShowsTheReason() = runBlocking {
        val orchestrator = AgentOrchestrator.forLocalTest(
            config = ggufConfig(),
            memory = ThreeTierMemoryManager(),
            client = HangingClient(),
            stepTimeoutMs = 200L
        )
        orchestrator.attachBridge(ScriptedBridge())
        orchestrator.submitCommand("open YouTube and search for Kentucky ballistics")
        val finished = orchestrator.awaitIdleForTest(3_000L)

        assertTrue(finished)
        assertEquals(AgentPhase.ERROR, orchestrator.uiState.value.phase)
        assertTrue(orchestrator.uiState.value.detailMessage.contains("timed out", ignoreCase = true))
        assertFalse(orchestrator.uiState.value.phase == AgentPhase.THINKING)
    }

    @Test
    fun missingAccessibilityServiceFailsImmediatelyInsteadOfWorking() {
        val orchestrator = AgentOrchestrator.forLocalTest(
            config = ggufConfig(),
            memory = ThreeTierMemoryManager(),
            client = ScriptedClient(emptyList())
        )
        orchestrator.submitCommand("open YouTube and search for Kentucky ballistics")
        assertEquals(AgentPhase.ERROR, orchestrator.uiState.value.phase)
        assertTrue(orchestrator.uiState.value.detailMessage.contains("accessibility", ignoreCase = true))
    }

    private fun ggufConfig() = AgentConfig(
        provider = LlmProviderKind.ON_DEVICE_GGUF,
        enableFastPath = false,
        localGgufModelPath = "/data/user/0/com.skydive.fold/files/gguf/Huihui-Qwen3-4B-Instruct-2507-abliterated.Q4_K_M.gguf",
        localGgufFileName = "Huihui-Qwen3-4B-Instruct-2507-abliterated.Q4_K_M.gguf",
        localGgufSizeBytes = 2_400_000_000L
    )

    private class ScriptedClient(
        private val replies: List<String>
    ) : LlmClient {
        private var index = 0
        override suspend fun decideNextAction(
            systemPrompt: String,
            userPrompt: String,
            screenshotBase64Jpeg: String?,
            recentVisualFrames: List<com.skydive.fold.core.perception.TimedVisualFrame>,
            onStreamDelta: ((String) -> Unit)?
        ): LlmResponse {
            val raw = replies.getOrElse(index) { """{"action":"done","message":"Done"}""" }
            index++
            return LlmResponse(
                payload = LocalGgufPromptFormatter.parseActionJson(raw),
                tier = ExecutionTier.LOCAL_GGUF,
                rawText = raw
            )
        }
    }

    private class HangingClient : LlmClient {
        override suspend fun decideNextAction(
            systemPrompt: String,
            userPrompt: String,
            screenshotBase64Jpeg: String?,
            recentVisualFrames: List<com.skydive.fold.core.perception.TimedVisualFrame>,
            onStreamDelta: ((String) -> Unit)?
        ): LlmResponse {
            delay(5_000L)
            return LlmResponse(
                payload = LocalGgufPromptFormatter.parseActionJson("""{"action":"done","message":"late"}"""),
                tier = ExecutionTier.LOCAL_GGUF
            )
        }
    }

    private class ScriptedBridge : DeviceExecutorBridge {
        val executed = mutableListOf<String>()
        private var screen = "home"

        override suspend fun captureSnapshot(
            includeScreenshot: Boolean,
            forceFresh: Boolean,
            drawMarks: Boolean,
            highRes: Boolean
        ): ScreenSnapshot {
            val nodes = when (screen) {
                "youtube" -> listOf(
                    node(1, "Home", clickable = true),
                    node(2, "Search", clickable = true),
                    node(3, "Search YouTube", editable = true)
                )
                "search" -> listOf(
                    node(3, "Search YouTube", editable = true),
                    node(4, "Search", clickable = true)
                )
                else -> listOf(node(1, "YouTube", clickable = true))
            }
            return ScreenSnapshot(
                packageName = if (screen == "home") "com.sec.android.app.launcher" else "com.google.android.youtube",
                nodes = nodes,
                geometry = DisplayGeometry()
            )
        }

        override suspend fun executeAction(action: AgentAction, snapshot: ScreenSnapshot): String {
            when (action) {
                is AgentAction.OpenApp -> {
                    executed += "open_app:${action.appName.ifBlank { action.packageName }}"
                    screen = "youtube"
                }
                is AgentAction.TapNode -> {
                    executed += "tap:${action.somId}"
                    screen = "search"
                }
                is AgentAction.TypeText -> executed += "type:${action.text}"
                is AgentAction.PressKey -> executed += "press_key:${action.keyName.lowercase()}"
                is AgentAction.SystemKey -> executed += action.label
                is AgentAction.Done -> executed += "done"
                else -> executed += action.label
            }
            return "OK"
        }

        override fun showTapIndicator(xNorm: Int, yNorm: Int) = Unit
        override fun speakIfEnabled(text: String) = Unit

        private fun node(id: Int, label: String, clickable: Boolean = false, editable: Boolean = false) = UiNode(
            somId = id,
            text = label,
            role = if (editable) "EditText" else "Button",
            isClickable = clickable,
            isEditable = editable,
            boundsPx = NodeRect(0, id * 40, 200, id * 40 + 30),
            boundsNorm = NodeRect(0, id * 40, 200, id * 40 + 30)
        )
    }
}
