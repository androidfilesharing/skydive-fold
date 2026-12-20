package com.skydive.fold.core.routing

import android.util.Log
import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.config.AgentConfigStore
import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.llm.LlmClientFactory
import com.skydive.fold.core.llm.LlmProviderKind
import com.skydive.fold.core.llm.LocalGgufRuntime
import com.skydive.fold.core.llm.SystemPrompts
import com.skydive.fold.core.safety.OnDeviceConfirmationPolicy
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.memory.TaskRecord
import com.skydive.fold.core.memory.ThreeTierMemoryManager
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.UiTreePruner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

interface DeviceExecutorBridge {
    suspend fun captureSnapshot(
        includeScreenshot: Boolean,
        forceFresh: Boolean = false,
        drawMarks: Boolean = true,
        highRes: Boolean = false
    ): ScreenSnapshot

    /** Lightweight raw screen bitmap without UI tree traversal or Base64 JPEG roundtrip. */
    suspend fun captureRawLiveBitmap(): android.graphics.Bitmap? = null

    suspend fun executeAction(action: AgentAction, snapshot: ScreenSnapshot): String
    fun showTapIndicator(xNorm: Int, yNorm: Int)
    fun speakIfEnabled(text: String)
}

/**
 * Skydive Fold 4.0 — Lean Companion Orchestrator:
 * - Layer 0: Instant Local Fast-Path (Rp 0, <0.2s) for Quick Examples & typed commands
 * - Layer 1: Direct single-engine Gemini Flash Lite fallback when user types while Live is off
 * Zero multi-provider cascades, zero DeepBrain, zero Split-Brain delegation, zero 5-cursor bloat.
 */
class AgentOrchestrator private constructor(
    private val configStore: AgentConfigStore?,
    private val memory: ThreeTierMemoryManager,
    private val fixedConfig: AgentConfig?,
    private val clientOverride: com.skydive.fold.core.llm.LlmClient?,
    private val stepTimeoutMs: Long,
    private val skipNativeRuntime: Boolean
) {
    constructor(
        configStore: AgentConfigStore,
        memory: ThreeTierMemoryManager
    ) : this(configStore, memory, null, null, com.skydive.fold.core.llm.LocalGgufSettings.ON_DEVICE_STEP_TIMEOUT_MS, false)

    private fun currentConfig(): AgentConfig = fixedConfig ?: configStore!!.config.value
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null
    private var confirmationGate: CompletableDeferred<Boolean>? = null
    private var handoffResumeGate: CompletableDeferred<Boolean>? = null

    @Volatile
    private var bridge: DeviceExecutorBridge? = null

    private val _uiState = MutableStateFlow(
        AgentUiState(mode = (fixedConfig ?: configStore?.config?.value)?.defaultMode ?: AgentMode.ACTION)
    )
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    fun attachBridge(deviceBridge: DeviceExecutorBridge?) {
        bridge = deviceBridge
    }

    fun setMode(mode: AgentMode) {
        configStore?.update { it.copy(defaultMode = mode) }
        _uiState.update { it.copy(mode = mode) }
    }

    fun updateLiveTranscript(text: String, isListening: Boolean) {
        _uiState.update {
            it.copy(
                phase = if (isListening) AgentPhase.LISTENING else if (it.phase == AgentPhase.LISTENING) AgentPhase.IDLE else it.phase,
                liveTranscript = text,
                statusHeadline = if (isListening) "Listening..." else it.statusHeadline
            )
        }
    }

    fun confirmPendingAction(proceed: Boolean) {
        confirmationGate?.complete(proceed)
        confirmationGate = null
        if (!proceed) stop("Cancelled")
    }

    fun resumeFromSecureHandoff() {
        handoffResumeGate?.complete(true)
        handoffResumeGate = null
    }

    fun stop(reason: String = "Stopped") {
        confirmationGate?.complete(false)
        confirmationGate = null
        handoffResumeGate?.complete(false)
        handoffResumeGate = null
        LocalGgufRuntime.cancelGeneration()
        activeJob?.cancel()
        activeJob = null
        _uiState.update {
            it.copy(
                phase = AgentPhase.IDLE,
                statusHeadline = reason,
                detailMessage = "",
                pendingConfirmation = null,
                handoffReason = null,
                visualAnnotation = null
            )
        }
    }

    fun showSetupMessage(headline: String, detail: String) {
        _uiState.update {
            it.copy(
                phase = AgentPhase.ERROR,
                statusHeadline = headline,
                detailMessage = detail
            )
        }
    }

    fun showLoadingMessage(headline: String) {
        _uiState.update {
            it.copy(
                phase = AgentPhase.THINKING,
                statusHeadline = headline,
                detailMessage = ""
            )
        }
    }

    fun clearLoadingMessage() {
        _uiState.update { s ->
            if (s.phase == AgentPhase.THINKING && s.statusHeadline.startsWith("Loading")) {
                s.copy(
                    phase = AgentPhase.IDLE,
                    statusHeadline = "",
                    detailMessage = ""
                )
            } else s
        }
    }

    fun clearTransientMessage() {
        _uiState.update { s ->
            if (s.phase == AgentPhase.DONE || s.phase == AgentPhase.IDLE || s.phase == AgentPhase.ERROR) {
                s.copy(
                    phase = AgentPhase.IDLE,
                    statusHeadline = "",
                    detailMessage = "",
                    liveTranscript = "",
                    visualAnnotation = null
                )
            } else s
        }
    }

    fun showGlidingAnnotation(action: AgentAction, snapshot: ScreenSnapshot) {
        when (action) {
            is AgentAction.TapNode -> {
                snapshot.nodes.firstOrNull { it.somId == action.somId }?.let { n ->
                    updateAnnotation(VisualAnnotation(boundsNorm = n.boundsNorm, tapPointNorm = n.boundsNorm.centerX to n.boundsNorm.centerY, caption = action.label))
                }
            }
            is AgentAction.TapNormalized -> updateAnnotation(VisualAnnotation(tapPointNorm = action.xNorm to action.yNorm, caption = action.label))
            is AgentAction.LongPressNode -> {
                snapshot.nodes.firstOrNull { it.somId == action.somId }?.let { n ->
                    updateAnnotation(VisualAnnotation(boundsNorm = n.boundsNorm, tapPointNorm = n.boundsNorm.centerX to n.boundsNorm.centerY, caption = action.label))
                }
            }
            is AgentAction.LongPressNormalized -> updateAnnotation(VisualAnnotation(tapPointNorm = action.xNorm to action.yNorm, caption = action.label))
            is AgentAction.DoubleTapNode -> {
                snapshot.nodes.firstOrNull { it.somId == action.somId }?.let { n ->
                    updateAnnotation(VisualAnnotation(boundsNorm = n.boundsNorm, tapPointNorm = n.boundsNorm.centerX to n.boundsNorm.centerY, caption = action.label))
                }
            }
            is AgentAction.DoubleTapNormalized -> updateAnnotation(VisualAnnotation(tapPointNorm = action.xNorm to action.yNorm, caption = action.label))
            is AgentAction.DragNormalized -> updateAnnotation(
                VisualAnnotation(
                    tapPointNorm = action.startXNorm to action.startYNorm,
                    swipeEndNorm = action.endXNorm to action.endYNorm,
                    caption = action.label
                )
            )
            is AgentAction.PinchZoom -> {
                val (f1, f2) = action.computeTwoFingerEndpoints()
                updateAnnotation(
                    VisualAnnotation(
                        tapPointNorm = f1.first,
                        swipeEndNorm = f1.second,
                        secondaryStartNorm = f2.first,
                        secondaryEndNorm = f2.second,
                        caption = action.label
                    )
                )
            }
            is AgentAction.TwoFingerTap -> updateAnnotation(
                VisualAnnotation(
                    tapPointNorm = action.x1Norm to action.y1Norm,
                    swipeEndNorm = action.x1Norm to action.y1Norm,
                    secondaryStartNorm = action.x2Norm to action.y2Norm,
                    secondaryEndNorm = action.x2Norm to action.y2Norm,
                    caption = action.label
                )
            )
            is AgentAction.Swipe -> {
                val (s, e) = when (action.direction) {
                    SwipeDirection.DOWN -> (500 to 720) to (500 to 260)
                    SwipeDirection.UP -> (500 to 260) to (500 to 720)
                    SwipeDirection.LEFT -> (780 to 520) to (220 to 520)
                    SwipeDirection.RIGHT -> (220 to 520) to (780 to 520)
                }
                updateAnnotation(VisualAnnotation(tapPointNorm = s, swipeEndNorm = e, caption = action.label))
            }
            is AgentAction.GuideHighlight -> updateAnnotation(
                VisualAnnotation(boundsNorm = action.boundsNorm, caption = action.instruction, isGuidance = true)
            )
            else -> Unit
        }
    }

    private fun updateAnnotation(ann: VisualAnnotation?) {
        _uiState.update { it.copy(visualAnnotation = ann) }
    }

    fun clearVisualAnnotation() {
        _uiState.update { it.copy(visualAnnotation = null) }
    }

    fun syncLiveStatus(phase: AgentPhase, headline: String, detail: String = "") {
        _uiState.update {
            it.copy(
                phase = phase,
                statusHeadline = headline,
                detailMessage = detail,
                activeTier = if (phase == AgentPhase.IDLE) null else ExecutionTier.CLOUD_FRONTIER
            )
        }
    }

    fun submitCommand(rawGoal: String) {
        val goal = rawGoal.trim()
        if (goal.isEmpty()) return
        val currentBridge = bridge
        if (currentBridge == null) {
            _uiState.update {
                it.copy(
                    phase = AgentPhase.ERROR,
                    statusHeadline = "Accessibility is off",
                    detailMessage = "Turn on the Skydive Fold accessibility service first."
                )
            }
            return
        }

        activeJob?.cancel()
        activeJob = scope.launch {
            runLeanTaskLoop(goal, currentBridge)
        }
    }

    private suspend fun runLeanTaskLoop(goal: String, currentBridge: DeviceExecutorBridge) {
        val startedAt = System.currentTimeMillis()
        val cfg = currentConfig()
        val mode = _uiState.value.mode
        memory.startNewTask(goal)
        _uiState.update {
            it.copy(
                phase = AgentPhase.THINKING,
                currentGoal = goal,
                statusHeadline = "Reading screen…",
                detailMessage = "",
                stepNumber = 0,
                visualAnnotation = null
            )
        }

        try {
            // Layer 0: Instant Local Fast-Path (Rp 0, <0.2s)
            val snap0 = currentBridge.captureSnapshot(includeScreenshot = false, forceFresh = true)
            if (cfg.enableFastPath && mode == AgentMode.ACTION) {
                val fast = FastPathEngine.tryMatch(goal, snap0.nodes, mode)
                runCatching { Log.i(TAG, "Fast path ${if (fast != null) "matched" else "missed"} chars=${goal.length} nodes=${snap0.nodes.size}") }
                if (fast != null) {
                    showGlidingAnnotation(fast.action, snap0)
                    val out = currentBridge.executeAction(fast.action, snap0)
                    val latency = System.currentTimeMillis() - startedAt
                    val doneLabel = out.ifBlank { fast.action.label }
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.DONE,
                            activeTier = ExecutionTier.LOCAL_FAST,
                            statusHeadline = doneLabel,
                            detailMessage = doneLabel,
                            lastAnswer = doneLabel,
                            localActionsSaved = it.localActionsSaved + 1,
                            lastLatencyMs = latency
                        )
                    }
                    memory.recordCompletedTask(
                        TaskRecord(
                            goal = goal,
                            dominantTier = ExecutionTier.LOCAL_FAST,
                            stepsCount = 1,
                            totalLatencyMs = latency,
                            estimatedCostUsd = 0.0,
                            status = doneLabel
                        )
                    )
                    return
                }
            } else {
                runCatching { Log.i(TAG, "Fast path skipped enabled=${cfg.enableFastPath} mode=${mode.name}") }
            }

            // Layer 1: Provider loop for typed commands (cloud or on-device GGUF)
            if (!cfg.hasInferenceReady) {
                val local = cfg.provider == LlmProviderKind.ON_DEVICE_GGUF
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.ERROR,
                        statusHeadline = if (local) "GGUF model missing" else "API key missing",
                        detailMessage = if (local) {
                            "Select a .gguf model in Settings. No API key or internet is required."
                        } else {
                            "Add an API key for the selected provider in Settings."
                        }
                    )
                }
                return
            }

            if (!skipNativeRuntime && cfg.provider == LlmProviderKind.ON_DEVICE_GGUF && !LocalGgufRuntime.isLoaded()) {
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.THINKING,
                        statusHeadline = "Loading GGUF model...",
                        detailMessage = cfg.localGgufFileName
                    )
                }
                val (loaded, loadMsg) = LocalGgufRuntime.load(cfg)
                if (!loaded) {
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.ERROR,
                            statusHeadline = "Could not load GGUF model",
                            detailMessage = loadMsg
                        )
                    }
                    return
                }
            }

            val client = clientOverride ?: LlmClientFactory.create(cfg)
            val localGguf = cfg.provider == LlmProviderKind.ON_DEVICE_GGUF
            val sysPrompt = if (localGguf) {
                com.skydive.fold.core.llm.LocalGgufPromptFormatter.compactSystemPrompt(mode)
            } else {
                SystemPrompts.buildMainSystemPrompt(mode, cfg.speechLanguage)
            }
            val maxSteps = 16
            var totalCost = 0.0
            var stepsDone = 0
            val inferenceTier = if (localGguf) ExecutionTier.LOCAL_GGUF else ExecutionTier.CLOUD_FRONTIER
            val includeScreenshot = !localGguf

            for (step in 1..maxSteps) {
                _uiState.update { it.copy(phase = AgentPhase.THINKING, stepNumber = step, statusHeadline = "Reading screen…") }
                val snap = currentBridge.captureSnapshot(includeScreenshot = includeScreenshot, forceFresh = true, drawMarks = includeScreenshot)
                if (snap.isFlagSecureDetected) {
                    val resumed = pauseForSecureHandoff("Secure screen detected. Finish this step yourself.")
                    if (!resumed) return
                    continue
                }

                val uiTree = if (localGguf) UiTreePruner.formatOnDevicePrompt(snap) else UiTreePruner.formatCompactPrompt(snap)
                val userPrompt = buildString {
                    if (localGguf) {
                        appendLine("Goal: $goal")
                    } else {
                        appendLine(memory.buildMemoryContextPrompt(snap.packageName))
                        appendLine()
                    }
                    appendLine(uiTree)
                }

                _uiState.update { it.copy(phase = AgentPhase.THINKING, statusHeadline = "Thinking…") }
                val resp = try {
                    if (localGguf) {
                        withTimeout(stepTimeoutMs) {
                            client.decideNextAction(
                                systemPrompt = sysPrompt,
                                userPrompt = userPrompt,
                                screenshotBase64Jpeg = null
                            )
                        }
                    } else {
                        client.decideNextAction(
                            systemPrompt = sysPrompt,
                            userPrompt = userPrompt,
                            screenshotBase64Jpeg = if (includeScreenshot) snap.screenshotBase64Jpeg else null
                        )
                    }
                } catch (_: TimeoutCancellationException) {
                    LocalGgufRuntime.cancelGeneration()
                    runCatching { Log.w(TAG, "On-device GGUF step timed out after ${stepTimeoutMs}ms") }
                    if (localGguf && recoverSimpleLocalGoal(goal, mode, currentBridge, startedAt)) {
                        return
                    }
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.ERROR,
                            statusHeadline = "On-device step timed out",
                            detailMessage = "The local model timed out after ${stepTimeoutMs / 1000}s."
                        )
                    }
                    return
                }
                totalCost += resp.estimatedCostUsd
                _uiState.update {
                    it.copy(
                        activeTier = inferenceTier,
                        cloudCallsMade = if (localGguf) it.cloudCallsMade else it.cloudCallsMade + 1,
                        sessionCostUsd = it.sessionCostUsd + resp.estimatedCostUsd,
                        lastLatencyMs = resp.latencyMs
                    )
                }

                val action = parseAction(resp.payload, snap)
                if (action is AgentAction.UnknownAction || resp.payload.action.equals("error", ignoreCase = true)) {
                    if (localGguf && stepsDone == 0 && recoverSimpleLocalGoal(goal, mode, currentBridge, startedAt)) {
                        return
                    }
                    val reason = resp.payload.answer?.ifBlank { null }
                        ?: "The model returned an action Sky could not use."
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.ERROR,
                            statusHeadline = "Could not read the model action",
                            detailMessage = reason.take(160)
                        )
                    }
                    return
                }
                if (action is AgentAction.Done) {
                    if (localGguf && stepsDone == 0 && recoverSimpleLocalGoal(goal, mode, currentBridge, startedAt)) {
                        return
                    }
                    val ans = action.answer.ifBlank { "Done" }
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.DONE,
                            statusHeadline = ans,
                            detailMessage = ans,
                            lastAnswer = ans,
                            visualAnnotation = null
                        )
                    }
                    memory.recordCompletedTask(
                        TaskRecord(
                            goal = goal,
                            dominantTier = inferenceTier,
                            stepsCount = stepsDone,
                            totalLatencyMs = System.currentTimeMillis() - startedAt,
                            estimatedCostUsd = totalCost,
                            status = ans
                        )
                    )
                    return
                }
                if (action is AgentAction.GuideHighlight) {
                    showGlidingAnnotation(action, snap)
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.GUIDING,
                            statusHeadline = action.instruction,
                            detailMessage = action.instruction,
                            lastAnswer = action.instruction
                        )
                    }
                    return
                }
                if (action is AgentAction.RequestSecureHandoff) {
                    val ok = pauseForSecureHandoff(action.reason)
                    if (!ok) return
                    continue
                }
                if (action is AgentAction.AskUser) {
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.DONE,
                            statusHeadline = action.question,
                            detailMessage = action.question,
                            lastAnswer = action.question
                        )
                    }
                    return
                }

                OnDeviceConfirmationPolicy.ignoreModelFlags(null, resp.payload.sensitive)
                val targetNode = when (action) {
                    is AgentAction.TapNode -> snap.nodes.firstOrNull { it.somId == action.somId }
                    is AgentAction.LongPressNode -> snap.nodes.firstOrNull { it.somId == action.somId }
                    is AgentAction.DoubleTapNode -> snap.nodes.firstOrNull { it.somId == action.somId }
                    is AgentAction.TypeText -> action.somId?.let { id -> snap.nodes.firstOrNull { it.somId == id } }
                    else -> null
                }
                val risk = OnDeviceConfirmationPolicy.classifyAction(
                    action = action,
                    packageName = snap.packageName,
                    targetText = targetNode?.text ?: action.label,
                    contentDescription = targetNode?.contentDescription.orEmpty(),
                    viewId = targetNode?.viewId.orEmpty(),
                    extraSensitivePackages = cfg.extraSensitivePackageSet
                )
                if (cfg.confirmSensitiveActions && risk != ActionRiskLevel.NONE) {
                    val approved = awaitConfirmation(action)
                    if (!approved) return
                }

                _uiState.update { it.copy(phase = AgentPhase.ACTING, statusHeadline = liveActionStatus(action)) }
                showGlidingAnnotation(action, snap)
                val out = currentBridge.executeAction(action, snap)
                stepsDone++
                delay(280L)
                val afterSnap = currentBridge.captureSnapshot(includeScreenshot = false, forceFresh = true)
                memory.recordStep(
                    tier = inferenceTier,
                    actionSummary = action.label,
                    outcome = out,
                    latencyMs = resp.latencyMs,
                    newFingerprint = afterSnap.stateFingerprint,
                    beforeFingerprint = snap.stateFingerprint,
                    thought = resp.payload.thought,
                    packageName = afterSnap.packageName
                )
            }

            _uiState.update {
                it.copy(
                    phase = AgentPhase.DONE,
                    statusHeadline = "Step limit reached",
                    detailMessage = "Continue with the next command when you are ready."
                )
            }
        } catch (cancelled: CancellationException) {
            if (_uiState.value.phase == AgentPhase.THINKING || _uiState.value.phase == AgentPhase.ACTING) {
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.ERROR,
                        statusHeadline = "Command stopped",
                        detailMessage = "The command was cancelled before it finished."
                    )
                }
            }
            throw cancelled
        } catch (t: Throwable) {
            Log.e(TAG, "Task loop error: ${t.message}", t)
            if (currentConfig().provider == LlmProviderKind.ON_DEVICE_GGUF &&
                recoverSimpleLocalGoal(goal, _uiState.value.mode, currentBridge, startedAt)
            ) {
                return
            }
            _uiState.update {
                it.copy(
                    phase = AgentPhase.ERROR,
                    statusHeadline = "Could not run that command",
                    detailMessage = t.message?.take(120).orEmpty()
                )
            }
        } finally {
            val phase = _uiState.value.phase
            if (phase == AgentPhase.THINKING || phase == AgentPhase.ACTING) {
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.ERROR,
                        statusHeadline = "Command stopped",
                        detailMessage = "The command ended before Sky finished."
                    )
                }
            }
        }
    }

    private suspend fun recoverSimpleLocalGoal(
        goal: String,
        mode: AgentMode,
        currentBridge: DeviceExecutorBridge,
        startedAt: Long
    ): Boolean {
        if (mode != AgentMode.ACTION) return false
        val snap = runCatching {
            currentBridge.captureSnapshot(includeScreenshot = false, forceFresh = true)
        }.getOrNull() ?: return false
        val fast = FastPathEngine.tryMatch(goal, snap.nodes, mode) ?: return false
        runCatching { Log.i(TAG, "Recovered simple on-device command with a local action") }
        showGlidingAnnotation(fast.action, snap)
        val out = currentBridge.executeAction(fast.action, snap)
        val latency = System.currentTimeMillis() - startedAt
        val doneLabel = out.ifBlank { fast.action.label }
        _uiState.update {
            it.copy(
                phase = AgentPhase.DONE,
                activeTier = ExecutionTier.LOCAL_FAST,
                statusHeadline = doneLabel,
                detailMessage = doneLabel,
                lastAnswer = doneLabel,
                localActionsSaved = it.localActionsSaved + 1,
                lastLatencyMs = latency
            )
        }
        memory.recordCompletedTask(
            TaskRecord(
                goal = goal,
                dominantTier = ExecutionTier.LOCAL_FAST,
                stepsCount = 1,
                totalLatencyMs = latency,
                estimatedCostUsd = 0.0,
                status = doneLabel
            )
        )
        return true
    }

    private fun liveActionStatus(action: AgentAction): String {
        return when (action) {
            is AgentAction.OpenApp -> "Opening ${action.appName.ifBlank { action.packageName }}…"
            is AgentAction.TypeText -> "Typing ${action.text.take(32)}…"
            is AgentAction.PressKey -> if (action.keyName.equals("enter", true)) "Submitting search…" else "Pressing ${action.keyName}…"
            is AgentAction.TapNode -> action.label.ifBlank { "Tapping…" }
            else -> action.label.ifBlank { "Working…" }
        }
    }

    private suspend fun awaitConfirmation(action: AgentAction): Boolean {
        val gate = CompletableDeferred<Boolean>()
        confirmationGate = gate
        _uiState.update {
            it.copy(
                phase = AgentPhase.AWAITING_CONFIRMATION,
                pendingConfirmation = PendingConfirmation(action, action.label, 0)
            )
        }
        val approved = withTimeoutOrNull(30_000L) { gate.await() } ?: false
        _uiState.update { it.copy(pendingConfirmation = null) }
        return approved
    }

    private suspend fun pauseForSecureHandoff(reason: String): Boolean {
        val gate = CompletableDeferred<Boolean>()
        handoffResumeGate = gate
        _uiState.update {
            it.copy(phase = AgentPhase.SECURE_HANDOFF, handoffReason = reason, statusHeadline = reason)
        }
        val resumed = withTimeoutOrNull(120_000L) { gate.await() } ?: false
        _uiState.update { it.copy(handoffReason = null) }
        return resumed
    }

    private fun parseAction(p: LlmActionPayload, snap: ScreenSnapshot): AgentAction {
        val act = p.action.lowercase().trim()
        OnDeviceConfirmationPolicy.ignoreModelFlags(null, p.sensitive)
        val sensitive = false
        return when (act) {
            "tap" -> {
                val id = p.som_id
                if (id != null) AgentAction.TapNode(id, p.instruction ?: "Tap #$id", sensitive)
                else AgentAction.TapNormalized(p.x ?: 500, p.y ?: 500, p.instruction ?: "Tap", sensitive)
            }
            "tap_xy" -> AgentAction.TapNormalized((p.x ?: 500).coerceIn(0, 1000), (p.y ?: 500).coerceIn(0, 1000), p.instruction ?: "Tap", sensitive)
            "long_press" -> {
                val id = p.som_id
                if (id != null) AgentAction.LongPressNode(id, (p.duration_ms ?: 750).toLong(), p.instruction ?: "Long press", sensitive)
                else AgentAction.LongPressNormalized(p.x ?: 500, p.y ?: 500, (p.duration_ms ?: 750).toLong(), p.instruction ?: "Long press", sensitive)
            }
            "long_press_xy" -> AgentAction.LongPressNormalized(p.x ?: 500, p.y ?: 500, (p.duration_ms ?: 750).toLong(), p.instruction ?: "Long press", sensitive)
            "double_tap" -> {
                val id = p.som_id
                if (id != null) AgentAction.DoubleTapNode(id, p.instruction ?: "Double tap")
                else AgentAction.DoubleTapNormalized(p.x ?: 500, p.y ?: 500, p.instruction ?: "Double tap")
            }
            "drag_xy" -> AgentAction.DragNormalized(p.x1 ?: p.x ?: 500, p.y1 ?: p.y ?: 500, p.x2 ?: 500, p.y2 ?: 500, (p.duration_ms ?: 450).toLong(), p.instruction ?: "Drag")
            "pinch_zoom" -> AgentAction.PinchZoom(p.x ?: 500, p.y ?: 500, p.zoom_in ?: true, p.spread ?: 220, (p.duration_ms ?: 420).toLong())
            "two_finger_tap" -> AgentAction.TwoFingerTap(p.x1 ?: 350, p.y1 ?: 500, p.x2 ?: 650, p.y2 ?: 500, (p.duration_ms ?: 110).toLong())
            "type" -> AgentAction.TypeText(p.som_id, p.text.orEmpty(), p.submit == true, p.append == true, p.clear_only == true, p.x, p.y)
            "swipe" -> {
                val dir = when (p.direction?.lowercase()) {
                    "up" -> SwipeDirection.UP
                    "left" -> SwipeDirection.LEFT
                    "right" -> SwipeDirection.RIGHT
                    else -> SwipeDirection.DOWN
                }
                AgentAction.Swipe(dir, repeat = (p.repeat ?: 1).coerceIn(1, 4), pane = p.pane ?: "full")
            }
            "scroll_and_find" -> AgentAction.ScrollAndFind(
                query = p.query.orEmpty(),
                direction = if (p.direction.equals("up", true)) SwipeDirection.UP else SwipeDirection.DOWN,
                maxScrolls = (p.max_scrolls ?: 5).coerceIn(1, 7),
                tapWhenFound = p.tap_when_found ?: true,
                pane = p.pane ?: "full"
            )
            "key" -> {
                val k = when (p.key?.lowercase()) {
                    "home" -> SystemKeyAction.HOME
                    "recents" -> SystemKeyAction.RECENTS
                    "notifications" -> SystemKeyAction.NOTIFICATIONS
                    "quick_settings" -> SystemKeyAction.QUICK_SETTINGS
                    else -> SystemKeyAction.BACK
                }
                AgentAction.SystemKey(k)
            }
            "press_key" -> AgentAction.PressKey(p.key.orEmpty())
            "open_app" -> AgentAction.OpenApp(p.package_name.orEmpty(), p.app_name.orEmpty())
            "deep_action" -> {
                val kind = when (p.intent_kind?.lowercase()) {
                    "youtube_search" -> DeepIntentKind.YOUTUBE_SEARCH
                    "spotify_search" -> DeepIntentKind.SPOTIFY_SEARCH
                    "shopee_search" -> DeepIntentKind.SHOPEE_SEARCH
                    "tokopedia_search" -> DeepIntentKind.TOKOPEDIA_SEARCH
                    "maps_navigate" -> DeepIntentKind.MAPS_NAVIGATION
                    "maps_search" -> DeepIntentKind.MAPS_SEARCH
                    "whatsapp_chat" -> DeepIntentKind.WHATSAPP_CHAT
                    "play_store_search" -> DeepIntentKind.PLAY_STORE_SEARCH
                    "open_url" -> DeepIntentKind.WEB_URL
                    "settings_page" -> DeepIntentKind.SETTINGS_PAGE
                    else -> DeepIntentKind.WEB_SEARCH
                }
                val q = if (kind == DeepIntentKind.WHATSAPP_CHAT && !p.message.isNullOrBlank()) "${p.query}|${p.message}" else p.query.orEmpty()
                AgentAction.LaunchDeepIntent(kind, q, p.instruction ?: "Quick action")
            }
            "device_control" -> {
                val kind = runCatching { DeviceControlKind.valueOf(p.control.orEmpty().uppercase()) }.getOrNull()
                    ?: return AgentAction.Done(p.answer ?: "Unknown control")
                AgentAction.DeviceControl(kind, p.value, p.minutes, p.text ?: p.stream, p.instruction ?: kind.name, sensitive)
            }
            "guide" -> {
                val b: NodeRect? = p.som_id?.let { id -> snap.nodes.firstOrNull { it.somId == id }?.boundsNorm }
                AgentAction.GuideHighlight(p.som_id, b, p.instruction ?: "Tap here")
            }
            "wait" -> AgentAction.Wait((p.duration_ms ?: 1000).toLong(), p.expected_text)
            "handoff" -> AgentAction.RequestSecureHandoff(p.instruction ?: "Secure screen")
            "ask_user" -> AgentAction.AskUser(p.answer ?: p.instruction ?: "Need confirmation")
            "done" -> AgentAction.Done(p.answer ?: p.instruction ?: "Done")
            else -> AgentAction.UnknownAction(act)
        }
    }

    companion object {
        private const val TAG = "SkydiveOrch"

        fun forLocalTest(
            config: AgentConfig,
            memory: ThreeTierMemoryManager,
            client: com.skydive.fold.core.llm.LlmClient,
            stepTimeoutMs: Long = com.skydive.fold.core.llm.LocalGgufSettings.ON_DEVICE_STEP_TIMEOUT_MS
        ): AgentOrchestrator {
            return AgentOrchestrator(
                configStore = null,
                memory = memory,
                fixedConfig = config,
                clientOverride = client,
                stepTimeoutMs = stepTimeoutMs,
                skipNativeRuntime = true
            )
        }
    }

    suspend fun awaitIdleForTest(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val phase = _uiState.value.phase
            val jobActive = activeJob?.isActive == true
            if (!jobActive && (phase == AgentPhase.DONE || phase == AgentPhase.ERROR || phase == AgentPhase.IDLE)) {
                return true
            }
            delay(20L)
        }
        return false
    }
}
