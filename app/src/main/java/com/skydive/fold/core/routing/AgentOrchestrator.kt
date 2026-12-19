package com.skydive.fold.core.routing

import android.util.Log
import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.config.AgentConfigStore
import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.config.CloudProvider
import com.skydive.fold.core.config.VisionAttachMode
import com.skydive.fold.core.llm.ChatGptResponsesClient
import com.skydive.fold.core.llm.DeepBrainAdvisor
import com.skydive.fold.core.llm.GeminiClient
import com.skydive.fold.core.llm.LlmClient
import com.skydive.fold.core.llm.LlmResponse
import com.skydive.fold.core.llm.OpenAiCompatibleClient
import com.skydive.fold.core.llm.SystemPrompts
import com.skydive.fold.core.perception.SkyInkController
import com.skydive.fold.core.perception.SkyInkStreamParser
import java.net.URLEncoder
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.memory.TaskRecord
import com.skydive.fold.core.memory.ThreeTierMemoryManager
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.TimedVisualFrame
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
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bridge interface implemented by Android services (Accessibility + Shizuku + Intents).
 */
interface DeviceExecutorBridge {
    suspend fun captureSnapshot(
        includeScreenshot: Boolean,
        forceFresh: Boolean = false,
        drawMarks: Boolean = true,
        highRes: Boolean = false
    ): ScreenSnapshot
    suspend fun executeAction(action: AgentAction, snapshot: ScreenSnapshot): String
    fun showTapIndicator(xNorm: Int, yNorm: Int)
    fun speakIfEnabled(text: String)
}

enum class DelegatedStatus {
    COMPLETED,
    NEEDS_USER_INPUT,
    CANCELLED,
    MAX_STEPS,
    ERROR
}

data class DelegatedMilestone(
    val phase: AgentPhase,
    val step: Int,
    val maxSteps: Int,
    val headline: String,
    val detail: String,
    val needsVoiceNarration: Boolean = false
)

data class DelegatedTaskResult(
    val status: DelegatedStatus,
    val summary: String,
    val stepsExecuted: Int,
    val finalSnapshot: ScreenSnapshot? = null
)

private data class DelegatedRunConfig(
    val appHint: String? = null,
    val maxStepsOverride: Int? = null,
    val interactiveCoPilot: Boolean = false,
    val watchCondition: String? = null,
    val lockedPackage: String? = null,
    val onMilestone: (DelegatedMilestone) -> Unit,
    val onConfirmSensitive: suspend (ActionRiskLevel, String, String, AgentAction, ScreenSnapshot) -> Boolean,
    val onSecureHandoff: suspend (String) -> Boolean
)

/**
 * The 3-Tier Orchestrator:
 *   Layer 0: FastPathEngine (Rp 0, <0.25s)
 *   Layer 1: Optional Local NPU llama.cpp (Sico-GUI-4B, Rp 0)
 *   Layer 2: Cloud Frontier (GPT-6.1 Terra / Gemini 3.8 Flash) + optional UI-TARS Visual Fallback
 */
class AgentOrchestrator(
    private val configStore: AgentConfigStore,
    private val memory: ThreeTierMemoryManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null
    private var confirmationGate: CompletableDeferred<Boolean>? = null
    @Volatile
    private var steeringWakeGate: CompletableDeferred<Unit>? = null
    private var handoffResumeGate: CompletableDeferred<Boolean>? = null
    @Volatile
    private var localNpuBackoffUntilMs: Long = 0L

    @Volatile
    private var bridge: DeviceExecutorBridge? = null

    private val _uiState = MutableStateFlow(
        AgentUiState(mode = configStore.config.value.defaultMode)
    )
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    fun attachBridge(deviceBridge: DeviceExecutorBridge?) {
        bridge = deviceBridge
    }

    fun setMode(mode: AgentMode) {
        configStore.update { it.copy(defaultMode = mode) }
        _uiState.update { it.copy(mode = mode) }
    }

    fun updateLiveTranscript(text: String, isListening: Boolean) {
        _uiState.update {
            it.copy(
                phase = if (isListening) AgentPhase.LISTENING else if (it.phase == AgentPhase.LISTENING) AgentPhase.IDLE else it.phase,
                liveTranscript = text,
                statusHeadline = if (isListening) "Mendengarkan..." else it.statusHeadline
            )
        }
    }

    fun confirmPendingAction(proceed: Boolean) {
        confirmationGate?.complete(proceed)
        confirmationGate = null
        if (!proceed) {
            stop("Dibatalkan oleh kamu")
        }
    }

    fun resumeFromSecureHandoff() {
        handoffResumeGate?.complete(true)
        handoffResumeGate = null
    }

    suspend fun awaitSecureHandoffResume(reason: String): Boolean = pauseForSecureHandoff(reason)

    fun stop(reason: String = "Dihentikan") {
        confirmationGate?.complete(false)
        confirmationGate = null
        handoffResumeGate?.complete(false)
        handoffResumeGate = null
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

    fun clearTransientMessage() {
        _uiState.update { state ->
            if (state.phase == AgentPhase.DONE || state.phase == AgentPhase.IDLE || state.phase == AgentPhase.ERROR) {
                state.copy(
                    phase = AgentPhase.IDLE,
                    statusHeadline = "",
                    detailMessage = "",
                    liveTranscript = "",
                    visualAnnotation = null
                )
            } else {
                state
            }
        }
    }

    fun showGlidingAnnotation(action: AgentAction, snapshot: ScreenSnapshot) {
        when (action) {
            is AgentAction.TapNode -> {
                snapshot.nodes.firstOrNull { it.somId == action.somId }?.let { node ->
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                boundsNorm = node.boundsNorm,
                                tapPointNorm = node.boundsNorm.centerX to node.boundsNorm.centerY,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.TapNormalized -> {
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = action.xNorm to action.yNorm,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.LongPressNode -> {
                snapshot.nodes.firstOrNull { it.somId == action.somId }?.let { node ->
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                boundsNorm = node.boundsNorm,
                                tapPointNorm = node.boundsNorm.centerX to node.boundsNorm.centerY,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.LongPressNormalized -> {
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = action.xNorm to action.yNorm,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.DoubleTapNode -> {
                snapshot.nodes.firstOrNull { it.somId == action.somId }?.let { node ->
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                boundsNorm = node.boundsNorm,
                                tapPointNorm = node.boundsNorm.centerX to node.boundsNorm.centerY,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.DoubleTapNormalized -> {
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = action.xNorm to action.yNorm,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.DragNormalized -> {
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = action.startXNorm to action.startYNorm,
                            swipeEndNorm = action.endXNorm to action.endYNorm,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.PinchZoom -> {
                val (f1, f2) = action.computeTwoFingerEndpoints()
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = f1.first,
                            swipeEndNorm = f1.second,
                            secondaryStartNorm = f2.first,
                            secondaryEndNorm = f2.second,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.ActionBatch -> {
                val pts = MultiCursorBatchGuard.extractBatchTargetPoints(action.steps, snapshot)
                if (pts.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                tapPointNorm = pts.first(),
                                multiTargetsNorm = pts,
                                multiActiveIndex = 0,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.TypeText -> {
                val target = action.somId?.let { id -> snapshot.nodes.firstOrNull { it.somId == id } }
                    ?: if (action.xNorm == null && action.yNorm == null) snapshot.nodes.firstOrNull { it.isEditable } else null
                if (target != null) {
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                boundsNorm = target.boundsNorm,
                                tapPointNorm = target.boundsNorm.centerX to target.boundsNorm.centerY,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                } else if (action.xNorm != null && action.yNorm != null) {
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                tapPointNorm = action.xNorm to action.yNorm,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.Swipe -> {
                val (startPt, endPt) = when (action.direction) {
                    SwipeDirection.DOWN -> (500 to 740) to (500 to 280)
                    SwipeDirection.UP -> (500 to 280) to (500 to 740)
                    SwipeDirection.LEFT -> (780 to 500) to (220 to 500)
                    SwipeDirection.RIGHT -> (220 to 500) to (780 to 500)
                }
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = startPt,
                            swipeEndNorm = endPt,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            else -> Unit
        }
    }

    fun showMultiCursorBatchStep(
        allPointsNorm: List<Pair<Int, Int>>,
        activeIndex: Int,
        activePointNorm: Pair<Int, Int>? = allPointsNorm.getOrNull(activeIndex),
        caption: String = ""
    ) {
        val targetPt = activePointNorm ?: allPointsNorm.getOrNull(activeIndex) ?: return
        _uiState.update {
            it.copy(
                visualAnnotation = VisualAnnotation(
                    tapPointNorm = targetPt,
                    multiTargetsNorm = allPointsNorm,
                    multiActiveIndex = activeIndex.coerceIn(0, allPointsNorm.size),
                    caption = caption,
                    isGuidance = false
                )
            )
        }
    }

    fun clearVisualAnnotation() {
        _uiState.update { it.copy(visualAnnotation = null) }
    }

    fun syncExternalPhase(phase: AgentPhase, headline: String, detail: String) {
        _uiState.update {
            it.copy(
                phase = phase,
                statusHeadline = headline,
                detailMessage = detail,
                lastAnswer = if (phase == AgentPhase.DONE && detail.isNotBlank()) detail else it.lastAnswer
            )
        }
    }

    fun isWaitingForScreenChange(): Boolean = steeringWakeGate != null

    fun injectSteering(note: String) {
        val clean = note.trim()
        if (clean.isEmpty()) return
        val phase = _uiState.value.phase
        if (phase == AgentPhase.THINKING || phase == AgentPhase.ACTING || steeringWakeGate != null) {
            memory.injectMidTaskSteering(clean)
            steeringWakeGate?.complete(Unit)
            _uiState.update {
                it.copy(
                    statusHeadline = "Arahan baru diterima",
                    detailMessage = "Mengarahkan: $clean"
                )
            }
        } else {
            submitCommand(clean)
        }
    }

    fun submitCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isEmpty()) return

        // Instant voice stop command
        val lower = command.lowercase()
        if (lower in setOf("stop", "berhenti", "batal", "cancel", "diam")) {
            com.skydive.fold.SkydiveApp.instance.liveEngine.stopSession("Dihentikan lewat suara")
            stop("Dihentikan lewat suara")
            return
        }

        // If a task is currently running mid-flight and user sends a short steering phrase, steer instead of resetting!
        val currentPhase = _uiState.value.phase
        if ((currentPhase == AgentPhase.THINKING || currentPhase == AgentPhase.ACTING) && activeJob?.isActive == true) {
            injectSteering(command)
            return
        }

        val currentBridge = bridge
        if (currentBridge == null) {
            _uiState.update {
                it.copy(
                    phase = AgentPhase.ERROR,
                    statusHeadline = "Layanan Aksesibilitas belum aktif",
                    detailMessage = "Aktifkan Skydive Fold di Pengaturan Aksesibilitas terlebih dahulu."
                )
            }
            return
        }

        // Strict mutual exclusion: if Gemini Live is running, cleanly stop Live before Classic takes over
        runCatching {
            val live = com.skydive.fold.SkydiveApp.instance.liveEngine
            if (live.state.value.isActive) {
                live.stopSession("Beralih ke eksekusi Classic")
            }
        }

        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                runTaskLoop(command, currentBridge, delegated = null)
            } finally {
                // Seamlessly resume hands-free listening as soon as execution completes
                runCatching { com.skydive.fold.SkydiveApp.instance.voiceController.resumeIfHandsFreeActive() }
            }
        }
    }

    /**
     * Skydive 3.0 Unified Voice Shell <-> Frontier Autonomous Agent Bridge:
     * Executes a full multi-step autonomous phone task while Gemini Live stays CONNECTED as the
     * Voice Shell (never stops Live, never touches VoiceController/TTS, streams live milestones,
     * routes sensitive confirmations to Live's 120Hz HUD + Voice confirm gate, and cancels cleanly
     * on coroutine cancellation from voice barge-in / Volume Down / Orb tap!).
     */
    suspend fun executeDelegatedTask(
        goal: String,
        appHint: String? = null,
        maxStepsOverride: Int? = null,
        interactiveCoPilot: Boolean = false,
        watchCondition: String? = null,
        lockedPackage: String? = null,
        onMilestone: (DelegatedMilestone) -> Unit,
        onConfirmSensitive: suspend (ActionRiskLevel, String, String, AgentAction, ScreenSnapshot) -> Boolean,
        onSecureHandoff: suspend (String) -> Boolean
    ): DelegatedTaskResult {
        val currentBridge = bridge ?: return DelegatedTaskResult(
            status = DelegatedStatus.ERROR,
            summary = "Layanan Aksesibilitas belum aktif.",
            stepsExecuted = 0
        )
        // Cancel any lingering Classic job without touching Gemini Live!
        activeJob?.cancel()
        activeJob = null
        val maxCap = if (interactiveCoPilot) 120 else 35
        val delegatedCfg = DelegatedRunConfig(
            appHint = appHint?.trim()?.takeIf { it.isNotBlank() },
            maxStepsOverride = maxStepsOverride?.coerceIn(3, maxCap) ?: if (interactiveCoPilot) 90 else null,
            interactiveCoPilot = interactiveCoPilot,
            watchCondition = watchCondition?.trim()?.takeIf { it.isNotBlank() },
            lockedPackage = lockedPackage?.trim()?.takeIf { it.isNotBlank() },
            onMilestone = onMilestone,
            onConfirmSensitive = onConfirmSensitive,
            onSecureHandoff = onSecureHandoff
        )
        return runTaskLoop(goal.trim(), currentBridge, delegated = delegatedCfg)
    }

    private suspend fun runTaskLoop(
        command: String,
        executor: DeviceExecutorBridge,
        delegated: DelegatedRunConfig? = null
    ): DelegatedTaskResult {
        val cfg = configStore.config.value
        val mode = _uiState.value.mode
        val effectiveMaxSteps = delegated?.maxStepsOverride ?: cfg.maxStepsPerTask
        val taskStart = System.currentTimeMillis()
        var taskCostUsd = 0.0
        var dominantTier = ExecutionTier.LOCAL_FAST
        var stepsExecuted = 0
        var latestSnap: ScreenSnapshot? = null

        if (delegated == null) {
            runCatching { com.skydive.fold.SkydiveApp.instance.voiceController.pauseForAgentExecution() }
        }
        val baseGoal = if (!delegated?.appHint.isNullOrBlank() &&
            !command.contains(delegated!!.appHint!!, ignoreCase = true)
        ) {
            "$command (aplikasi terkait: ${delegated.appHint})"
        } else {
            command
        }
        val enrichedGoal = if (delegated?.interactiveCoPilot == true) {
            val condPart = delegated.watchCondition?.let { " | Kondisi/pemicu aktif: $it" }.orEmpty()
            "[ACTIVE COLLABORATION MODE: Simpan catatan kumulatif posisi & fakta visual dari semua frame ke working_note di setiap langkah. Jika layar menunjukkan sedang menunggu aksi/giliran pengguna, kembalikan action=\"await_change\" dengan instruction=\"Giliranmu!\" — JANGAN tap di luar giliran dan JANGAN done sebelum seluruh sesi selesai!]$condPart — $baseGoal"
        } else {
            baseGoal
        }
        memory.startNewTask(enrichedGoal)
        if (delegated == null) {
            memory.recordConversationTurn("user", command)
        }
        _uiState.update {
            it.copy(
                phase = AgentPhase.THINKING,
                currentGoal = enrichedGoal,
                statusHeadline = "Memahami perintah...",
                detailMessage = command,
                stepNumber = 0,
                maxSteps = effectiveMaxSteps,
                plan = emptyList(),
                visualAnnotation = null,
                pendingConfirmation = null,
                handoffReason = null,
                liveTranscript = ""
            )
        }
        delegated?.onMilestone?.invoke(
            DelegatedMilestone(AgentPhase.THINKING, 0, effectiveMaxSteps, "Merencanakan tugas...", command)
        )

        try {
            // =========================================================================
            // LAYER 0: Instant Local Fast-Path (Rp 0, <0.25s) — skipped when delegated complex task
            // =========================================================================
            if (delegated == null && cfg.enableFastPath) {
                val fastStart = System.currentTimeMillis()
                val fastSnapshot = executor.captureSnapshot(includeScreenshot = false)
                latestSnap = fastSnapshot
                val fastMatch = FastPathEngine.tryMatch(command, fastSnapshot.nodes, mode)
                if (fastMatch != null) {
                    val allowed = guardIfSensitive(fastMatch.action, fastSnapshot, cfg, delegated)
                    if (!allowed) {
                        return DelegatedTaskResult(DelegatedStatus.CANCELLED, "Dibatalkan oleh pengguna", 0, fastSnapshot)
                    }

                    val rawOutcome = executeAndAnnotate(fastMatch.action, fastSnapshot, executor)
                    val continueAfter = fastMatch.shouldContinueToCloudAfter || rawOutcome.startsWith("CONTINUE_CLOUD:")
                    val cleanOutcome = rawOutcome.removePrefix("CONTINUE_CLOUD:").trim()
                    val elapsed = (System.currentTimeMillis() - fastStart).coerceAtLeast(1L)
                    stepsExecuted = 1
                    memory.recordStep(
                        tier = ExecutionTier.LOCAL_FAST,
                        actionSummary = fastMatch.action.label,
                        outcome = cleanOutcome,
                        latencyMs = elapsed,
                        newFingerprint = fastSnapshot.stateFingerprint,
                        beforeFingerprint = "",
                        packageName = fastSnapshot.packageName
                    )
                    if (!continueAfter) {
                        memory.recordCompletedTask(
                            TaskRecord(
                                goal = command,
                                status = "Selesai (Fast-Path)",
                                dominantTier = ExecutionTier.LOCAL_FAST,
                                stepsCount = 1,
                                totalLatencyMs = elapsed,
                                estimatedCostUsd = 0.0
                            )
                        )
                        val isGuide = fastMatch.action is AgentAction.GuideHighlight
                        if (!isGuide && _uiState.value.visualAnnotation != null) {
                            delay(380L)
                        }
                        val isInformativeOutcome = cleanOutcome.isNotBlank() &&
                            cleanOutcome !in setOf("OK", "Aplikasi dibuka", "Intent dijalankan", "Teks terisi")
                        val displayDetail = if (isInformativeOutcome) {
                            cleanOutcome
                        } else {
                            "${fastMatch.action.label} · ${elapsed} ms · Rp 0"
                        }
                        _uiState.update {
                            it.copy(
                                phase = if (isGuide) AgentPhase.GUIDING else AgentPhase.DONE,
                                activeTier = ExecutionTier.LOCAL_FAST,
                                lastLatencyMs = elapsed,
                                stepNumber = 1,
                                localActionsSaved = it.localActionsSaved + 1,
                                statusHeadline = fastMatch.action.label,
                                detailMessage = displayDetail,
                                lastAnswer = if (isInformativeOutcome) cleanOutcome else it.lastAnswer,
                                visualAnnotation = if (isGuide) it.visualAnnotation else null
                            )
                        }
                        executor.speakIfEnabled(if (isInformativeOutcome) cleanOutcome else fastMatch.action.label)
                        return DelegatedTaskResult(DelegatedStatus.COMPLETED, displayDetail, 1, fastSnapshot)
                    } else {
                        _uiState.update {
                            it.copy(
                                activeTier = ExecutionTier.LOCAL_FAST,
                                localActionsSaved = it.localActionsSaved + 1,
                                statusHeadline = fastMatch.action.label,
                                detailMessage = cleanOutcome.ifBlank { fastMatch.action.label }
                            )
                        }
                        delay(520L)
                    }
                }
            }

            // =========================================================================
            // FAST-TRACK B: Pure Knowledge / General Q&A (Classic mode only; Live handles Q&A directly!)
            // =========================================================================
            val primaryProvider = cfg.effectiveAutonomousProvider
            val fallbackProvider = resolveAutonomousFallbackProvider(cfg, primaryProvider)

            if (delegated == null && isPureKnowledgeQuestion(command)) {
                val cloudFastClient = buildCloudClient(cfg, primaryProvider, ExecutionTier.CLOUD_FRONTIER, forceLowEffort = true)
                val fallbackFastClient = fallbackProvider?.let { fb ->
                    buildCloudClient(cfg, fb, ExecutionTier.CLOUD_FALLBACK, forceLowEffort = true)
                }
                if (cloudFastClient != null || fallbackFastClient != null) {
                    val qaSystem = "You are Skydive Fold, a concise helpful AI assistant. " +
                        "Answer the user's question directly in Bahasa Indonesia (or match their language) in 2-4 crisp sentences. " +
                        "Output strictly valid JSON: {\"action\":\"done\",\"answer\":\"<your concise answer>\"}"
                    val qaResp = try {
                        (cloudFastClient ?: fallbackFastClient)!!.decideNextAction(qaSystem, command, screenshotBase64Jpeg = null)
                    } catch (e: Exception) {
                        if (cloudFastClient != null && fallbackFastClient != null) {
                            fallbackFastClient.decideNextAction(qaSystem, command, screenshotBase64Jpeg = null)
                        } else throw e
                    }
                    val answer = qaResp.payload.answer?.takeIf { it.isNotBlank() } ?: qaResp.rawText.take(360)
                    val totalMs = System.currentTimeMillis() - taskStart
                    memory.recordCompletedTask(
                        TaskRecord(
                            goal = command,
                            status = "Q&A Langsung",
                            dominantTier = qaResp.tier,
                            stepsCount = 1,
                            totalLatencyMs = totalMs,
                            estimatedCostUsd = qaResp.estimatedCostUsd
                        )
                    )
                    Log.d("SkydiveAgent", "Pure Q&A answered in ${totalMs}ms without screenshot!")
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.DONE,
                            activeTier = qaResp.tier,
                            lastLatencyMs = totalMs,
                            stepNumber = 1,
                            cloudCallsMade = it.cloudCallsMade + 1,
                            sessionCostUsd = it.sessionCostUsd + qaResp.estimatedCostUsd,
                            statusHeadline = "Jawaban",
                            detailMessage = answer,
                            lastAnswer = answer,
                            visualAnnotation = null
                        )
                    }
                    executor.speakIfEnabled(answer)
                    return DelegatedTaskResult(DelegatedStatus.COMPLETED, answer, 1, null)
                }
            }

            // =========================================================================
            // LAYER 1 (Local NPU) & LAYER 2 (Split-Brain Frontier Cloud + Auto-Fallback) Multi-Step Loop
            // =========================================================================
            val cloudClient = buildCloudClient(
                cfg,
                primaryProvider,
                ExecutionTier.CLOUD_FRONTIER,
                effortOverride = if (primaryProvider == CloudProvider.ZAI_GLM && cfg.glmReasoningEffort == "auto") "low" else null
            )
            val cloudHighClient = when {
                primaryProvider == CloudProvider.CHATGPT_OAUTH ->
                    buildCloudClient(cfg, CloudProvider.CHATGPT_OAUTH, ExecutionTier.CLOUD_FRONTIER, effortOverride = "medium")
                primaryProvider == CloudProvider.ZAI_GLM && cfg.glmReasoningEffort == "auto" ->
                    buildCloudClient(cfg, CloudProvider.ZAI_GLM, ExecutionTier.CLOUD_FRONTIER, effortOverride = "high")
                primaryProvider == CloudProvider.GEMINI ->
                    buildCloudClient(cfg, CloudProvider.GEMINI, ExecutionTier.CLOUD_FRONTIER, deepThinking = true)
                else -> cloudClient
            }
            val fallbackCloudClient = fallbackProvider?.let { fbProvider ->
                buildCloudClient(
                    cfg,
                    fbProvider,
                    ExecutionTier.CLOUD_FALLBACK,
                    effortOverride = if (fbProvider == CloudProvider.ZAI_GLM && cfg.glmReasoningEffort == "auto") "low" else null
                )
            }
            val fallbackHighClient = when (fallbackProvider) {
                CloudProvider.CHATGPT_OAUTH -> buildCloudClient(cfg, CloudProvider.CHATGPT_OAUTH, ExecutionTier.CLOUD_FALLBACK, effortOverride = "high")
                CloudProvider.ZAI_GLM -> if (cfg.glmReasoningEffort == "auto") {
                    buildCloudClient(cfg, CloudProvider.ZAI_GLM, ExecutionTier.CLOUD_FALLBACK, effortOverride = "high")
                } else fallbackCloudClient
                CloudProvider.GEMINI -> buildCloudClient(cfg, CloudProvider.GEMINI, ExecutionTier.CLOUD_FALLBACK, deepThinking = true)
                else -> fallbackCloudClient
            }
            val localNpuClient = if (cfg.enableLocalNpu && System.currentTimeMillis() >= localNpuBackoffUntilMs) {
                OpenAiCompatibleClient(
                    baseUrl = cfg.localNpuBaseUrl,
                    apiKey = "",
                    modelId = cfg.localNpuModel,
                    tier = ExecutionTier.LOCAL_NPU,
                    isLocal = true
                )
            } else {
                null
            }

            if (localNpuClient == null && cloudClient == null && fallbackCloudClient == null) {
                val errMsg = "Perintah kompleks butuh API Key (Gemini / Z.ai GLM-5.4 / OpenAI) atau Server NPU Lokal di tab Setelan."
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.ERROR,
                        statusHeadline = "API Key Cloud / NPU belum diatur",
                        detailMessage = errMsg
                    )
                }
                return DelegatedTaskResult(DelegatedStatus.ERROR, errMsg, 0, null)
            }

            val systemPrompt = SystemPrompts.buildMainSystemPrompt(mode, cfg.speechLanguage)
            var prevNodeCount = 0
            var lastActionOpenedScreen = true
            var lastStepFailedOrNoOp = false
            var doneVerifyRetries = 0
            var deepBrainRecoveryStep = -99
            var lastActionSignature = ""
            var identicalActionStreak = 0
            var carriedSnapshot: ScreenSnapshot? = null
            var lastStepCapturedAtMs = System.currentTimeMillis() - 3_500L

            for (step in 1..effectiveMaxSteps) {
                stepsExecuted = step
                // CRITICAL: Always clear our gliding Sky cursor BEFORE capturing the next screenshot
                // so our own cursor/ripple NEVER contaminates visual perception!
                if (_uiState.value.visualAnnotation != null) {
                    clearVisualAnnotation()
                    delay(45L)
                }

                _uiState.update {
                    it.copy(
                        phase = AgentPhase.THINKING,
                        stepNumber = step,
                        statusHeadline = "Menganalisis layar (Langkah $step)..."
                    )
                }
                delegated?.onMilestone?.invoke(
                    DelegatedMilestone(
                        phase = AgentPhase.THINKING,
                        step = step,
                        maxSteps = effectiveMaxSteps,
                        headline = "Menganalisis layar...",
                        detail = "${primaryProvider.displayName} · Langkah $step/$effectiveMaxSteps"
                    )
                )

                val needScreenshot = when (cfg.visionAttachMode) {
                    VisionAttachMode.ALWAYS -> true
                    VisionAttachMode.TEXT_ONLY -> false
                    VisionAttachMode.SMART -> step == 1 ||
                        memory.working.value.unchangedStateStreak >= 1 ||
                        lastActionOpenedScreen ||
                        lastStepFailedOrNoOp ||
                        prevNodeCount < 8
                }
                // Step 1 Speculative Pre-Warm Hit: consume fresh snapshot captured while user was speaking (~0ms wait!),
                // or reuse freshly captured HD post-action snapshot on Steps 2..N!
                val prewarmedStep1 = if (step == 1 && carriedSnapshot == null && cfg.enableSpeculativePrewarm) {
                    runCatching { SkydiveApp.instance.realtimePrewarmChannel.consumeFreshPrewarmedSnapshot() }.getOrNull()
                } else null
                val snapshot = if (prewarmedStep1 != null &&
                    (!needScreenshot || !prewarmedStep1.screenshotBase64Jpeg.isNullOrBlank())
                ) {
                    prewarmedStep1
                } else if (carriedSnapshot != null &&
                    (!needScreenshot || !carriedSnapshot!!.screenshotBase64Jpeg.isNullOrBlank())
                ) {
                    val reused = carriedSnapshot!!
                    carriedSnapshot = null
                    reused
                } else {
                    carriedSnapshot = null
                    executor.captureSnapshot(
                        includeScreenshot = needScreenshot,
                        forceFresh = step > 1,
                        drawMarks = true,
                        highRes = true
                    )
                }
                latestSnap = snapshot
                prevNodeCount = snapshot.nodes.size

                // Detect FLAG_SECURE black screen immediately
                if (snapshot.isFlagSecureDetected) {
                    val handoffMsg = "Layar sensitif (FLAG_SECURE) terdeteksi. Selesaikan manual lalu ketuk Lanjut."
                    val resumed = if (delegated != null) {
                        delegated.onMilestone(
                            DelegatedMilestone(AgentPhase.SECURE_HANDOFF, step, effectiveMaxSteps, "Layar sensitif (manual)", handoffMsg, needsVoiceNarration = true)
                        )
                        delegated.onSecureHandoff(handoffMsg)
                    } else {
                        pauseForSecureHandoff(handoffMsg)
                    }
                    if (!resumed) {
                        return DelegatedTaskResult(DelegatedStatus.CANCELLED, "Dihentikan pada layar aman", stepsExecuted, snapshot)
                    }
                    carriedSnapshot = null
                    continue
                }

                // Auto System-2 Deep Brain Stuck Recovery — skip redundant self-call when primary is ALREADY
                // a frontier ChatGPT/OpenAI model (avoids doubling step latency from ~3s to ~15s!)
                var deepBrainHint = ""
                val isStuckNow = memory.working.value.unchangedStateStreak >= 2 || identicalActionStreak >= 2
                val primaryIsAlreadyFrontierReasoning = primaryProvider == CloudProvider.CHATGPT_OAUTH ||
                    primaryProvider == CloudProvider.OPENAI
                if (isStuckNow && !primaryIsAlreadyFrontierReasoning && (step - deepBrainRecoveryStep) >= 3) {
                    deepBrainRecoveryStep = step
                    Log.w("SkydiveAgent", "Stuck detected at step $step (streak=${memory.working.value.unchangedStateStreak}, repeat=$identicalActionStreak) -> invoking System-2 DeepBrainAdvisor!")
                    delegated?.onMilestone?.invoke(
                        DelegatedMilestone(AgentPhase.THINKING, step, effectiveMaxSteps, "Otak Pemikir Dalam menganalisis...", "Mencari jalur alternatif")
                    )
                    val adviceRes = runSuspendCatching {
                        DeepBrainAdvisor.consultDeepBrain(
                            cfg = cfg,
                            goalOrProblem = "Agen tersangkut saat mengerjakan: $enrichedGoal. Berikan langkah konkret berbeda untuk layar sekarang.",
                            snapshot = snapshot,
                            memoryManager = memory
                        )
                    }.getOrNull()
                    if (adviceRes?.success == true && adviceRes.advice.isNotBlank()) {
                        deepBrainHint = adviceRes.advice
                    }
                }

                val shouldAttachApps = snapshot.installedAppsHint.isNotBlank() &&
                    (step == 1 ||
                        snapshot.packageName.contains("launcher") ||
                        snapshot.packageName == "com.skydive.fold")

                val projEngine = runCatching { SkydiveApp.instance.mediaProjectionEngine }.getOrNull()
                val recentVisualFrames = if (needScreenshot && projEngine != null && projEngine.isReadyForCapture() &&
                    delegated?.interactiveCoPilot == true &&
                    snapshot.nodes.size < 12
                ) {
                    projEngine.getRecentKeyframesSince(lastStepCapturedAtMs, maxFrames = 2)
                        .filter { it.dHash != snapshot.visualPixelHash }
                } else {
                    emptyList()
                }
                val visualTimelineSummary = if (projEngine != null && projEngine.isReadyForCapture()) {
                    projEngine.getLatestVisualSummarySince(lastStepCapturedAtMs)
                } else ""
                lastStepCapturedAtMs = System.currentTimeMillis()

                val userPrompt = buildString {
                    appendLine(memory.buildMemoryContextPrompt(snapshot.packageName))
                    if (deepBrainHint.isNotBlank()) {
                        appendLine()
                        appendLine("### SYSTEM-2 DEEP BRAIN RECOVERY ADVICE (FOLLOW THIS STRATEGY!)")
                        appendLine(deepBrainHint)
                    }
                    if (visualTimelineSummary.isNotBlank()) {
                        appendLine()
                        appendLine("### Recent Real-Time Visual Changes Observed on Screen")
                        appendLine(visualTimelineSummary)
                    }
                    if (shouldAttachApps) {
                        appendLine()
                        appendLine("### Installed Apps on This Phone")
                        appendLine(snapshot.installedAppsHint)
                    }
                    appendLine()
                    appendLine("### Current Screen Observation")
                    appendLine(UiTreePruner.formatCompactPrompt(snapshot))
                }

                val streamInkToFloatingPaper = wantsFloatingPaperDrawing(enrichedGoal)
                var startedLiveInkPaper = false
                val inkParser = if (streamInkToFloatingPaper) {
                    SkyInkStreamParser { newStrokes ->
                        if (!startedLiveInkPaper) {
                            startedLiveInkPaper = true
                            SkyInkController.beginStreamingSession("Sky sedang menggambar...")
                        }
                        SkyInkController.appendStreamedStrokes(newStrokes)
                    }
                } else null

                // Choose tier: UI-TARS (clean unmarked frame!) -> Local NPU -> Split-Brain Cloud Frontier -> Auto-Fallback
                val llmResp: LlmResponse = selectAndCallModel(
                    cfg = cfg,
                    executor = executor,
                    primaryProvider = primaryProvider,
                    fallbackProvider = fallbackProvider,
                    localClient = localNpuClient,
                    cloudClient = cloudClient,
                    cloudHighClient = cloudHighClient,
                    fallbackCloudClient = fallbackCloudClient,
                    fallbackHighClient = fallbackHighClient,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    snapshot = snapshot,
                    recentVisualFrames = recentVisualFrames,
                    onStreamDelta = inkParser?.let { parser -> { delta -> parser.feed(delta) } }
                )

                taskCostUsd += llmResp.estimatedCostUsd
                dominantTier = llmResp.tier

                val payload = llmResp.payload
                payload.plan?.takeIf { it.isNotEmpty() }?.let { memory.updatePlan(it) }
                payload.working_note?.takeIf { it.isNotBlank() }?.let { note ->
                    if (ThreeTierMemoryManager.isSafeMemoryWrite("task_note", note, maxValueLength = 1_250)) {
                        val key = if (delegated?.interactiveCoPilot == true || note.length > 260) {
                            "Memori & Status Visual Aktif"
                        } else {
                            "Catatan Langkah $step"
                        }
                        memory.saveWorkingNote(key, note.take(1_200))
                    }
                }
                payload.save_skill?.takeIf { it.name.isNotBlank() && it.steps.isNotBlank() }?.let { sk ->
                    if (ThreeTierMemoryManager.isSafeMemoryWrite(sk.name, sk.steps)) {
                        memory.saveLearnedSkill(
                            name = sk.name,
                            appPackage = snapshot.packageName,
                            triggerKeywords = sk.trigger_phrases,
                            steps = sk.steps
                        )
                    }
                }
                payload.remember_fact?.let { rf ->
                    if (ThreeTierMemoryManager.isSafeMemoryWrite(rf.key, rf.value)) {
                        memory.saveUserFact(rf.key, rf.value)
                    } else {
                        Log.w("SkydiveAgent", "Blocked suspicious remember_fact write: '${rf.key.take(40)}'")
                    }
                }
                payload.learn_playbook?.takeIf { it.isNotBlank() && snapshot.packageName.isNotBlank() }?.let { tip ->
                    if (ThreeTierMemoryManager.isSafeMemoryWrite(snapshot.packageName, tip)) {
                        memory.saveAppPlaybook(snapshot.packageName, snapshot.packageName.substringAfterLast('.'), tip)
                    } else {
                        Log.w("SkydiveAgent", "Blocked suspicious learn_playbook write for ${snapshot.packageName}")
                    }
                }

                val action = mapPayloadToAction(payload, snapshot, enrichedGoal)
                val xyHint = if (payload.x != null && payload.y != null) " xy=(${payload.x},${payload.y})" else ""
                Log.d(
                    "SkydiveAgent",
                    "Step $step [${llmResp.tier.badge} ${llmResp.latencyMs}ms] pkg=${snapshot.packageName} " +
                        "action=${payload.action} som=${payload.som_id}$xyHint thought=${payload.thought}"
                )

                _uiState.update {
                    it.copy(
                        activeTier = llmResp.tier,
                        lastLatencyMs = llmResp.latencyMs,
                        plan = memory.working.value.plan,
                        sessionCostUsd = it.sessionCostUsd + llmResp.estimatedCostUsd,
                        cloudCallsMade = if (llmResp.tier != ExecutionTier.LOCAL_NPU) it.cloudCallsMade + 1 else it.cloudCallsMade,
                        localActionsSaved = if (llmResp.tier == ExecutionTier.LOCAL_NPU) it.localActionsSaved + 1 else it.localActionsSaved,
                        detailMessage = payload.thought.ifBlank { action.label }
                    )
                }

                when (action) {
                    is AgentAction.UnknownAction -> {
                        // NEVER silently terminate on an unknown/hallucinated action name! Feed back error & recover!
                        val errOutcome = "ERROR: Aksi '${action.rawAction}' tidak valid. Gunakan salah satu dari: tap, tap_xy, long_press, double_tap, drag_xy, pinch_zoom, action_batch, type, swipe, scroll_and_find, key, press_key, open_app, deep_action, device_control, wait, ask_user, handoff, done."
                        Log.w("SkydiveAgent", "Step $step unknown action '${action.rawAction}' -> feeding back schema error")
                        lastStepFailedOrNoOp = true
                        memory.recordStep(
                            tier = llmResp.tier,
                            actionSummary = "Invalid(${action.rawAction})",
                            outcome = errOutcome,
                            latencyMs = llmResp.latencyMs,
                            newFingerprint = snapshot.stateFingerprint,
                            beforeFingerprint = snapshot.stateFingerprint,
                            thought = payload.thought,
                            packageName = snapshot.packageName
                        )
                        carriedSnapshot = snapshot
                        continue
                    }

                    is AgentAction.AskUser -> {
                        // Hand question cleanly back to Voice Shell (or UI in Classic mode)
                        val totalMs = System.currentTimeMillis() - taskStart
                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.DONE,
                                statusHeadline = "Perlu Pilihan Kamu",
                                detailMessage = action.question,
                                lastAnswer = action.question,
                                visualAnnotation = null
                            )
                        }
                        if (delegated == null) {
                            memory.recordConversationTurn("assistant", action.question)
                            executor.speakIfEnabled(action.question)
                        }
                        return DelegatedTaskResult(
                            status = DelegatedStatus.NEEDS_USER_INPUT,
                            summary = action.question,
                            stepsExecuted = stepsExecuted,
                            finalSnapshot = snapshot
                        )
                    }

                    is AgentAction.AwaitScreenChange -> {
                        val statusPill = action.statusLabel.ifBlank { "Giliranmu!" }.take(56)
                        identicalActionStreak = 0
                        lastStepFailedOrNoOp = false
                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.ACTING,
                                statusHeadline = statusPill,
                                detailMessage = payload.thought.ifBlank { "Memantau perubahan visual layar..." },
                                visualAnnotation = null
                            )
                        }
                        delegated?.onMilestone?.invoke(
                            DelegatedMilestone(
                                phase = AgentPhase.ACTING,
                                step = step,
                                maxSteps = effectiveMaxSteps,
                                headline = statusPill,
                                detail = statusPill,
                                needsVoiceNarration = false
                            )
                        )
                        val waitStartMs = System.currentTimeMillis()
                        val wakeGate = CompletableDeferred<Unit>()
                        steeringWakeGate = wakeGate
                        val lockedPkg = delegated?.lockedPackage
                        val proj = runCatching { SkydiveApp.instance.mediaProjectionEngine }.getOrNull()
                        val stillInTargetApp = try {
                            if (proj != null && proj.isReadyForCapture()) {
                                proj.awaitExternalVisualChangeAndSettle(
                                    sinceMs = waitStartMs,
                                    wakeSignal = wakeGate,
                                    settleQuietMs = 680L,
                                    maxWaitMs = 90_000L,
                                    isStillInTargetApp = {
                                        if (lockedPkg.isNullOrBlank()) true
                                        else {
                                            val curPkg = runSuspendCatching {
                                                executor.captureSnapshot(includeScreenshot = false, forceFresh = false).packageName
                                            }.getOrNull().orEmpty()
                                            curPkg.isBlank() || curPkg == lockedPkg
                                        }
                                    }
                                )
                            } else {
                                // Fallback watcher when MediaProjection isn't granted: poll tree/pixel fingerprint cleanly
                                val deadline = System.currentTimeMillis() + 60_000L
                                val baseFp = snapshot.stateFingerprint
                                var stayed = true
                                while (System.currentTimeMillis() < deadline && !wakeGate.isCompleted) {
                                    delay(750L)
                                    val probe = executor.captureSnapshot(
                                        includeScreenshot = snapshot.nodes.size < 8,
                                        forceFresh = true,
                                        drawMarks = false,
                                        highRes = false
                                    )
                                    if (!lockedPkg.isNullOrBlank() && probe.packageName.isNotBlank() && probe.packageName != lockedPkg) {
                                        stayed = false
                                        break
                                    }
                                    if (probe.stateFingerprint != baseFp) {
                                        delay(550L)
                                        break
                                    }
                                }
                                stayed
                            }
                        } finally {
                            steeringWakeGate = null
                        }
                        if (!stillInTargetApp) {
                            return DelegatedTaskResult(
                                status = DelegatedStatus.COMPLETED,
                                summary = "Sesi pantau kolaboratif berakhir karena berpindah aplikasi.",
                                stepsExecuted = stepsExecuted,
                                finalSnapshot = latestSnap
                            )
                        }
                        lastStepCapturedAtMs = waitStartMs
                        carriedSnapshot = null
                        continue
                    }

                    is AgentAction.DrawInk -> {
                        if (!action.drawInAppCanvas && action.canvasSomId == null) {
                            val summaryMsg = "${action.strokes.size} goresan selesai digambar! Ketuk Simpan untuk menyimpan PNG."
                            SkyInkController.finishWithValidatedStrokes(action.strokes, summaryMsg)
                            val totalMs = System.currentTimeMillis() - taskStart
                            memory.recordCompletedTask(
                                TaskRecord(
                                    goal = command,
                                    status = "Gambar Live",
                                    dominantTier = dominantTier,
                                    stepsCount = stepsExecuted,
                                    totalLatencyMs = totalMs,
                                    estimatedCostUsd = taskCostUsd
                                )
                            )
                            _uiState.update {
                                it.copy(
                                    phase = AgentPhase.DONE,
                                    statusHeadline = "Gambar Selesai",
                                    detailMessage = summaryMsg,
                                    lastAnswer = summaryMsg,
                                    visualAnnotation = null
                                )
                            }
                            if (delegated == null) {
                                executor.speakIfEnabled("Gambarnya sudah jadi!")
                            }
                            return DelegatedTaskResult(
                                status = DelegatedStatus.COMPLETED,
                                summary = summaryMsg,
                                stepsExecuted = stepsExecuted,
                                finalSnapshot = snapshot
                            )
                        } else {
                            // Dismiss floating paper if any and draw real physical strokes directly inside the app canvas!
                            SkyInkController.dismiss()
                            _uiState.update {
                                it.copy(
                                    phase = AgentPhase.ACTING,
                                    statusHeadline = "Menggambar di kanvas (${action.strokes.size} goresan)..."
                                )
                            }
                            val drawOutcome = executor.executeAction(action, snapshot)
                            val afterSnap = waitUntilUiSettlesAndCapture(
                                executor = executor,
                                beforeSnap = snapshot,
                                action = action,
                                includeScreenshot = cfg.visionAttachMode != VisionAttachMode.TEXT_ONLY,
                                highRes = true
                            )
                            latestSnap = afterSnap
                            carriedSnapshot = afterSnap
                            memory.recordStep(
                                tier = llmResp.tier,
                                actionSummary = "draw_ink(${action.strokes.size} strokes)",
                                outcome = drawOutcome,
                                latencyMs = llmResp.latencyMs,
                                newFingerprint = "${afterSnap.stateFingerprint}|ink:$step",
                                beforeFingerprint = snapshot.stateFingerprint,
                                thought = payload.thought,
                                packageName = snapshot.packageName
                            )
                            continue
                        }
                    }

                    is AgentAction.Done -> {
                        // Pre-`done` Self-Verification Reflector Gate (prevents premature half-done exits!)
                        val uncheckedSteps = memory.working.value.plan.filter { !it.done }
                        val looksPremature = (uncheckedSteps.isNotEmpty() || lastStepFailedOrNoOp) &&
                            step < effectiveMaxSteps - 1 &&
                            doneVerifyRetries < 2
                        if (looksPremature) {
                            doneVerifyRetries++
                            val reason = if (uncheckedSteps.isNotEmpty()) {
                                "Masih ada rencana belum selesai: ${uncheckedSteps.joinToString(", ") { it.title }}"
                            } else {
                                "Langkah sebelumnya gagal atau tidak mengubah layar"
                            }
                            Log.w("SkydiveAgent", "Reflector intercepted premature done at step $step ($reason)")
                            memory.recordStep(
                                tier = llmResp.tier,
                                actionSummary = "ReflectorCheck",
                                outcome = "VERIFIKASI: $reason. Periksa layar sekarang — lanjutkan eksekusi jika tujuan '$enrichedGoal' belum benar-benar tuntas, atau konfirmasi done jika sudah beres.",
                                latencyMs = llmResp.latencyMs,
                                newFingerprint = snapshot.stateFingerprint,
                                beforeFingerprint = "",
                                thought = payload.thought,
                                packageName = snapshot.packageName
                            )
                            lastStepFailedOrNoOp = false
                            carriedSnapshot = snapshot
                            continue
                        }

                        val totalMs = System.currentTimeMillis() - taskStart
                        memory.recordCompletedTask(
                            TaskRecord(
                                goal = command,
                                status = "Selesai",
                                dominantTier = dominantTier,
                                stepsCount = stepsExecuted,
                                totalLatencyMs = totalMs,
                                estimatedCostUsd = taskCostUsd
                            )
                        )
                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.DONE,
                                statusHeadline = "Selesai",
                                detailMessage = action.answer,
                                lastAnswer = action.answer,
                                visualAnnotation = null
                            )
                        }
                        if (delegated == null) {
                            memory.recordConversationTurn("assistant", action.answer)
                            executor.speakIfEnabled(action.answer)
                        }
                        return DelegatedTaskResult(
                            status = DelegatedStatus.COMPLETED,
                            summary = action.answer,
                            stepsExecuted = stepsExecuted,
                            finalSnapshot = snapshot
                        )
                    }

                    is AgentAction.RequestSecureHandoff -> {
                        val resumed = if (delegated != null) {
                            delegated.onMilestone(
                                DelegatedMilestone(AgentPhase.SECURE_HANDOFF, step, effectiveMaxSteps, "Layar keamanan", action.reason, needsVoiceNarration = true)
                            )
                            delegated.onSecureHandoff(action.reason)
                        } else {
                            pauseForSecureHandoff(action.reason)
                        }
                        if (!resumed) {
                            return DelegatedTaskResult(DelegatedStatus.CANCELLED, "Dihentikan pada layar aman", stepsExecuted, snapshot)
                        }
                        carriedSnapshot = null
                        continue
                    }

                    is AgentAction.GuideHighlight -> {
                        executeAndAnnotate(action, snapshot, executor)
                        val totalMs = System.currentTimeMillis() - taskStart
                        memory.recordCompletedTask(
                            TaskRecord(
                                goal = command,
                                status = "Panduan",
                                dominantTier = dominantTier,
                                stepsCount = stepsExecuted,
                                totalLatencyMs = totalMs,
                                estimatedCostUsd = taskCostUsd
                            )
                        )
                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.GUIDING,
                                statusHeadline = "Panduan Visual",
                                detailMessage = action.instruction
                            )
                        }
                        if (delegated == null) {
                            executor.speakIfEnabled(action.instruction)
                        }
                        return DelegatedTaskResult(
                            status = DelegatedStatus.COMPLETED,
                            summary = action.instruction,
                            stepsExecuted = stepsExecuted,
                            finalSnapshot = snapshot
                        )
                    }

                    else -> {
                        // Track repeated identical actions for faster stuck detection
                        val actionSig = buildActionSignature(action, payload)
                        if (actionSig == lastActionSignature && action !is AgentAction.Swipe) {
                            identicalActionStreak++
                        } else {
                            identicalActionStreak = 0
                            lastActionSignature = actionSig
                        }

                        val allowed = guardIfSensitive(action, snapshot, cfg, delegated)
                        if (!allowed) {
                            return DelegatedTaskResult(DelegatedStatus.CANCELLED, "Dibatalkan oleh pengguna", stepsExecuted, snapshot)
                        }
                        val effectiveAction = if (action is AgentAction.ActionBatch && action.isSensitive) {
                            action.copy(preConfirmed = true)
                        } else {
                            action
                        }

                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.ACTING,
                                statusHeadline = effectiveAction.label
                            )
                        }
                        delegated?.onMilestone?.invoke(
                            DelegatedMilestone(
                                phase = AgentPhase.ACTING,
                                step = step,
                                maxSteps = effectiveMaxSteps,
                                headline = effectiveAction.label,
                                detail = payload.thought.ifBlank { effectiveAction.label }
                            )
                        )

                        val rawStepOutcome = executeAndAnnotate(effectiveAction, snapshot, executor)
                        val outcome = rawStepOutcome.removePrefix("CONTINUE_CLOUD:").trim()
                        lastActionOpenedScreen = effectiveAction is AgentAction.OpenApp ||
                            effectiveAction is AgentAction.LaunchDeepIntent ||
                            effectiveAction is AgentAction.DeviceControl ||
                            effectiveAction is AgentAction.SystemKey ||
                            effectiveAction is AgentAction.TapNode ||
                            effectiveAction is AgentAction.TapNormalized ||
                            effectiveAction is AgentAction.ActionBatch ||
                            effectiveAction is AgentAction.ScrollAndFind
                        Log.d("SkydiveAgent", "Step $step executed -> $outcome")

                        // Clear cursor animation after brief press ripple BEFORE post-action snapshot!
                        if (_uiState.value.visualAnnotation != null) {
                            delay(160L)
                            clearVisualAnnotation()
                        }

                        // Adaptive UI Settle Wait (exits fast ~220-450ms instead of blind 750/1250ms sleep!)
                        val afterSnapshot = waitUntilUiSettlesAndCapture(
                            executor = executor,
                            beforeSnap = snapshot,
                            action = effectiveAction,
                            includeScreenshot = cfg.visionAttachMode != VisionAttachMode.TEXT_ONLY,
                            highRes = true
                        )
                        latestSnap = afterSnapshot
                        carriedSnapshot = afterSnapshot

                        val isCanvasVisualAction = effectiveAction is AgentAction.PinchZoom ||
                            effectiveAction is AgentAction.DragNormalized ||
                            effectiveAction is AgentAction.DeviceControl
                        val stepFingerprint = if (isCanvasVisualAction && afterSnapshot.stateFingerprint == snapshot.stateFingerprint) {
                            "${afterSnapshot.stateFingerprint}|vis:$step:$outcome"
                        } else {
                            afterSnapshot.stateFingerprint
                        }
                        val uiDiffNote = buildUiDiffNote(snapshot, afterSnapshot)
                        lastStepFailedOrNoOp = outcome.startsWith("Gagal", ignoreCase = true) ||
                            outcome.startsWith("TARGET_MOVED_OFFSCREEN") ||
                            outcome.contains("tidak ditemukan", ignoreCase = true) ||
                            (!isCanvasVisualAction && stepFingerprint == snapshot.stateFingerprint)

                        val richActionSummary = buildRichActionSummary(effectiveAction, payload)
                        memory.recordStep(
                            tier = llmResp.tier,
                            actionSummary = richActionSummary,
                            outcome = outcome,
                            latencyMs = llmResp.latencyMs,
                            newFingerprint = stepFingerprint,
                            beforeFingerprint = snapshot.stateFingerprint,
                            thought = payload.thought,
                            packageName = snapshot.packageName,
                            uiDiffNote = uiDiffNote
                        )
                    }
                }
            }

            // Reached max steps cleanly
            val totalMs = System.currentTimeMillis() - taskStart
            val maxMsg = "Mencapai batas $effectiveMaxSteps langkah. Beri instruksi lanjutan jika masih perlu diteruskan."
            memory.recordCompletedTask(
                TaskRecord(
                    goal = command,
                    status = "Batas langkah",
                    dominantTier = dominantTier,
                    stepsCount = stepsExecuted,
                    totalLatencyMs = totalMs,
                    estimatedCostUsd = taskCostUsd
                )
            )
            _uiState.update {
                it.copy(
                    phase = AgentPhase.DONE,
                    statusHeadline = "Mencapai batas $effectiveMaxSteps langkah",
                    detailMessage = maxMsg,
                    visualAnnotation = null
                )
            }
            return DelegatedTaskResult(DelegatedStatus.MAX_STEPS, maxMsg, stepsExecuted, latestSnap)
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(visualAnnotation = null) }
            throw ce
        } catch (e: Exception) {
            Log.e("SkydiveAgent", "Task loop failed: ${e.message}", e)
            val errDetail = e.message?.take(180) ?: "Gagal memproses perintah."
            _uiState.update {
                it.copy(
                    phase = AgentPhase.ERROR,
                    statusHeadline = "Terjadi kendala",
                    detailMessage = errDetail,
                    visualAnnotation = null
                )
            }
            return DelegatedTaskResult(DelegatedStatus.ERROR, errDetail, stepsExecuted, latestSnap)
        } finally {
            _uiState.update { cur ->
                if (cur.phase != AgentPhase.GUIDING && cur.visualAnnotation != null) {
                    cur.copy(visualAnnotation = null)
                } else {
                    cur
                }
            }
        }
    }

    private suspend fun waitUntilUiSettlesAndCapture(
        executor: DeviceExecutorBridge,
        beforeSnap: ScreenSnapshot,
        action: AgentAction,
        includeScreenshot: Boolean,
        highRes: Boolean
    ): ScreenSnapshot {
        val (minWait, maxWait) = when (action) {
            is AgentAction.OpenApp -> 200L to 420L
            is AgentAction.LaunchDeepIntent -> 450L to 1200L
            is AgentAction.TypeText -> if (action.submit) 520L to 1350L else 240L to 520L
            is AgentAction.ScrollAndFind -> 220L to 460L
            is AgentAction.PinchZoom -> 260L to 420L
            is AgentAction.ActionBatch -> 300L to 550L
            is AgentAction.Wait -> 60L to 120L
            is AgentAction.DeviceControl -> 220L to 520L
            else -> 220L to 680L
        }
        delay(minWait)
        val deadline = System.currentTimeMillis() + (maxWait - minWait).coerceAtLeast(80L)
        var lastFp = beforeSnap.stateFingerprint
        var settledCount = 0
        while (System.currentTimeMillis() < deadline) {
            val probe = executor.captureSnapshot(includeScreenshot = false, forceFresh = true)
            val fp = probe.stateFingerprint
            if (fp != beforeSnap.stateFingerprint) {
                if (fp == lastFp) {
                    settledCount++
                    if (settledCount >= 1) break
                } else {
                    settledCount = 0
                }
            }
            lastFp = fp
            delay(110L)
        }
        return executor.captureSnapshot(
            includeScreenshot = includeScreenshot,
            forceFresh = true,
            drawMarks = true,
            highRes = highRes
        )
    }

    private fun buildUiDiffNote(before: ScreenSnapshot, after: ScreenSnapshot): String {
        val parts = mutableListOf<String>()
        if (before.packageName != after.packageName) {
            parts.add("app:${before.packageName.substringAfterLast('.')}->${after.packageName.substringAfterLast('.')}")
        }
        if (before.isKeyboardOpen != after.isKeyboardOpen) {
            parts.add(if (after.isKeyboardOpen) "kb:OPEN" else "kb:CLOSED")
        }
        val delta = after.nodes.size - before.nodes.size
        if (delta != 0) {
            parts.add("nodes:${if (delta > 0) "+$delta" else "$delta"}")
        }
        return parts.joinToString(", ")
    }

    private fun buildRichActionSummary(action: AgentAction, payload: LlmActionPayload): String {
        return when (action) {
            is AgentAction.TapNode -> "${action.label} [#${action.somId}]"
            is AgentAction.TapNormalized -> "tap_xy(${action.xNorm},${action.yNorm}) ${action.label}"
            is AgentAction.LongPressNode -> "${action.label} [#${action.somId}]"
            is AgentAction.LongPressNormalized -> "long_press_xy(${action.xNorm},${action.yNorm})"
            is AgentAction.DragNormalized -> "drag(${action.startXNorm},${action.startYNorm}->${action.endXNorm},${action.endYNorm})"
            is AgentAction.TypeText -> {
                val loc = action.somId?.let { "#$it" } ?: if (action.xNorm != null) "(${action.xNorm},${action.yNorm})" else "focused"
                "${action.label} @$loc"
            }
            else -> action.label.ifBlank { payload.action }
        }
    }

    private fun buildActionSignature(action: AgentAction, payload: LlmActionPayload): String {
        return when (action) {
            is AgentAction.TapNode -> "tap:${action.somId}"
            is AgentAction.TapNormalized -> "tapxy:${action.xNorm / 20}:${action.yNorm / 20}"
            is AgentAction.TypeText -> "type:${action.somId}:${action.text.take(24)}"
            is AgentAction.OpenApp -> "open:${action.packageName}"
            else -> "${payload.action}:${payload.som_id}:${payload.x}:${payload.y}:${payload.query}"
        }
    }

    private fun resolveAutonomousFallbackProvider(
        cfg: AgentConfig,
        primaryProvider: CloudProvider
    ): CloudProvider? {
        if (!cfg.enableAutoFallback) return null
        val order = listOf(
            CloudProvider.CHATGPT_OAUTH,
            CloudProvider.ZAI_GLM,
            CloudProvider.GEMINI,
            CloudProvider.OPENAI,
            CloudProvider.OPENROUTER
        ).filter { it != primaryProvider }
        return order.firstOrNull { cfg.hasCredentialsFor(it) }
    }

    private suspend inline fun <T> runSuspendCatching(block: suspend () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun selectAndCallModel(
        cfg: AgentConfig,
        executor: DeviceExecutorBridge,
        primaryProvider: CloudProvider,
        fallbackProvider: CloudProvider?,
        localClient: OpenAiCompatibleClient?,
        cloudClient: LlmClient?,
        cloudHighClient: LlmClient?,
        fallbackCloudClient: LlmClient?,
        fallbackHighClient: LlmClient?,
        systemPrompt: String,
        userPrompt: String,
        snapshot: ScreenSnapshot,
        recentVisualFrames: List<TimedVisualFrame> = emptyList(),
        onStreamDelta: ((String) -> Unit)? = null
    ): LlmResponse {
        val stuck = memory.working.value.unchangedStateStreak >= 2

        // Optional UI-TARS 1.5 visual specialist fallback: captures CLEAN UNMARKED HD frame (no cyan badges!)
        // and passes full execution trace so UI-TARS knows the exact sub-step & previous failures!
        if (cfg.enableUiTarsFallback &&
            cfg.openRouterApiKey.isNotBlank() &&
            (snapshot.nodes.size < 6 || stuck)
        ) {
            val cleanFrame = runSuspendCatching {
                executor.captureSnapshot(
                    includeScreenshot = true,
                    forceFresh = false,
                    drawMarks = false,
                    highRes = true
                ).screenshotBase64Jpeg
            }.getOrNull() ?: snapshot.screenshotBase64Jpeg
            if (!cleanFrame.isNullOrBlank()) {
                val uiTarsClient = OpenAiCompatibleClient(
                    baseUrl = CloudProvider.OPENROUTER.defaultBaseUrl,
                    apiKey = cfg.openRouterApiKey.trim(),
                    modelId = cfg.uiTarsModel,
                    tier = ExecutionTier.CLOUD_VISUAL_FALLBACK,
                    isLocal = false
                )
                val uiTarsPrompt = buildString {
                    appendLine("Goal: ${memory.working.value.goal}")
                    val recent = memory.working.value.stepSummaries.takeLast(4)
                    if (recent.isNotEmpty()) {
                        appendLine("Recent steps:")
                        recent.forEach { appendLine("- ${it.actionSummary} -> ${it.outcome}") }
                    }
                    appendLine("Find the exact pixel coordinate (0..1000) to tap on this clean screenshot.")
                }
                val uiTarsAttempt = runSuspendCatching {
                    uiTarsClient.decideNextAction(
                        systemPrompt = SystemPrompts.visualGroundingPrompt,
                        userPrompt = uiTarsPrompt,
                        screenshotBase64Jpeg = cleanFrame
                    )
                }
                if (uiTarsAttempt.isSuccess) return uiTarsAttempt.getOrThrow()
            }
        }

        // Layer 1: Try Local NPU (Sico-GUI-4B) when enabled, healthy, and not stuck
        if (localClient != null &&
            System.currentTimeMillis() >= localNpuBackoffUntilMs &&
            (!cfg.enableCloudBrain || (!stuck && snapshot.nodes.isNotEmpty()))
        ) {
            val localAttempt = runSuspendCatching {
                localClient.decideNextAction(systemPrompt, userPrompt, snapshot.screenshotBase64Jpeg)
            }
            if (localAttempt.isSuccess) return localAttempt.getOrThrow()
            localNpuBackoffUntilMs = System.currentTimeMillis() + 120_000L
            if (cloudClient == null && fallbackCloudClient == null) throw localAttempt.exceptionOrNull()!!
        }

        // Dynamic adaptive reasoning: only escalate to heavier reasoning after 2 consecutive no-ops
        // so fast models (GPT-6.2-Sol / Gemini / GLM-5.4) stay blazing fast on normal turns!
        val escalateReasoning = memory.working.value.unchangedStateStreak >= 2
        val activePrimary = if (escalateReasoning) (cloudHighClient ?: cloudClient) else cloudClient
        val activeFallback = if (escalateReasoning) (fallbackHighClient ?: fallbackCloudClient) else fallbackCloudClient

        // Layer 2: Primary Split-Brain Cloud Frontier with Automatic Failover (e.g. ChatGPT OAuth <-> GLM-5.4 <-> Gemini)
        if (activePrimary != null) {
            val primaryAttempt = runSuspendCatching {
                activePrimary.decideNextAction(systemPrompt, userPrompt, snapshot.screenshotBase64Jpeg, recentVisualFrames, onStreamDelta)
            }
            if (primaryAttempt.isSuccess) return primaryAttempt.getOrThrow()

            if (activeFallback != null) {
                val fbName = fallbackProvider?.displayName ?: "Cadangan"
                Log.w("SkydiveAgent", "Primary ${primaryProvider.displayName} failed (${primaryAttempt.exceptionOrNull()?.message}) -> auto-fallback to $fbName")
                _uiState.update {
                    it.copy(
                        statusHeadline = "Auto-fallback ke $fbName...",
                        detailMessage = "Provider utama sedang sibuk/limit, otomatis beralih ke $fbName."
                    )
                }
                return activeFallback.decideNextAction(systemPrompt, userPrompt, snapshot.screenshotBase64Jpeg, recentVisualFrames, onStreamDelta)
            }
            throw primaryAttempt.exceptionOrNull()!!
        }

        return activeFallback!!.decideNextAction(systemPrompt, userPrompt, snapshot.screenshotBase64Jpeg, recentVisualFrames, onStreamDelta)
    }

    private suspend fun guardIfSensitive(
        action: AgentAction,
        snapshot: ScreenSnapshot,
        cfg: AgentConfig,
        delegated: DelegatedRunConfig?
    ): Boolean {
        if (!cfg.confirmSensitiveActions || !action.isSensitive) return true

        val risk = classifyActionRiskForOrchestrator(action, snapshot)
        if (delegated != null) {
            return delegated.onConfirmSensitive(risk, action.label, action.label, action, snapshot)
        }

        val deferred = CompletableDeferred<Boolean>()
        confirmationGate = deferred

        val totalSec = cfg.confirmCountdownSeconds.coerceIn(2, 8)
        for (sec in totalSec downTo 1) {
            if (deferred.isCompleted) break
            _uiState.update {
                it.copy(
                    phase = AgentPhase.AWAITING_CONFIRMATION,
                    statusHeadline = if (risk == ActionRiskLevel.HIGH_HARD_CONFIRM) "Konfirmasi Aksi Kritis" else "Lanjut otomatis dalam ${sec}d",
                    detailMessage = action.label,
                    pendingConfirmation = PendingConfirmation(
                        action = action,
                        description = action.label,
                        secondsRemaining = sec
                    )
                )
            }
            val tapped = withTimeoutOrNull(1000L) { deferred.await() }
            if (tapped != null) {
                _uiState.update { it.copy(pendingConfirmation = null) }
                return tapped
            }
        }

        // 2-Tier Safety Parity with Live: MEDIUM_COUNTDOWN auto-proceeds after countdown unless cancelled;
        // HIGH_HARD_CONFIRM (Bayar / Transfer / Hapus permanen) always requires explicit tap!
        if (risk == ActionRiskLevel.MEDIUM_COUNTDOWN) {
            _uiState.update { it.copy(pendingConfirmation = null) }
            return true
        }

        _uiState.update {
            it.copy(
                pendingConfirmation = PendingConfirmation(
                    action = action,
                    description = action.label,
                    secondsRemaining = 0
                )
            )
        }
        val proceed = deferred.await()
        _uiState.update { it.copy(pendingConfirmation = null) }
        return proceed
    }

    private fun classifyActionRiskForOrchestrator(action: AgentAction, snapshot: ScreenSnapshot): ActionRiskLevel {
        val node = when (action) {
            is AgentAction.TapNode -> snapshot.nodes.firstOrNull { it.somId == action.somId }
            is AgentAction.LongPressNode -> snapshot.nodes.firstOrNull { it.somId == action.somId }
            else -> null
        }
        val classified = FastPathEngine.classifyActionRisk(
            text = node?.displayLabel ?: action.label,
            viewId = node?.viewId.orEmpty(),
            reason = action.label,
            isAggregatedCard = node?.isAggregatedCard == true,
            isUnlabeled = node?.isUnlabeled == true,
            packageName = snapshot.packageName
        )
        return if (classified != ActionRiskLevel.NONE) classified else ActionRiskLevel.MEDIUM_COUNTDOWN
    }

    private suspend fun pauseForSecureHandoff(reason: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        handoffResumeGate = deferred
        _uiState.update {
            it.copy(
                phase = AgentPhase.SECURE_HANDOFF,
                statusHeadline = "Layar Keamanan (Manual)",
                detailMessage = reason,
                handoffReason = reason,
                visualAnnotation = null
            )
        }
        val resumed = deferred.await()
        _uiState.update { it.copy(handoffReason = null) }
        return resumed
    }

    private suspend fun executeAndAnnotate(
        action: AgentAction,
        snapshot: ScreenSnapshot,
        executor: DeviceExecutorBridge
    ): String {
        val glideEnabled = configStore.config.value.enableGlidingCursor
        when (action) {
            is AgentAction.TapNode,
            is AgentAction.TapNormalized,
            is AgentAction.LongPressNode,
            is AgentAction.LongPressNormalized,
            is AgentAction.DoubleTapNode,
            is AgentAction.DoubleTapNormalized,
            is AgentAction.DragNormalized,
            is AgentAction.PinchZoom,
            is AgentAction.ActionBatch,
            is AgentAction.TypeText,
            is AgentAction.Swipe -> {
                showGlidingAnnotation(action, snapshot)
                if (glideEnabled && (action is AgentAction.TapNode || action is AgentAction.TapNormalized ||
                        action is AgentAction.LongPressNode || action is AgentAction.LongPressNormalized)
                ) {
                    delay(240L)
                } else if (glideEnabled && action is AgentAction.ActionBatch) {
                    delay(140L)
                }
            }
            is AgentAction.GuideHighlight -> {
                val bounds = action.boundsNorm ?: action.somId?.let { id ->
                    snapshot.nodes.firstOrNull { it.somId == id }?.boundsNorm
                }
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            boundsNorm = bounds,
                            tapPointNorm = bounds?.let { it.centerX to it.centerY },
                            caption = action.instruction,
                            isGuidance = true
                        )
                    )
                }
                return "Ditampilkan panduan visual"
            }
            else -> Unit
        }
        return executor.executeAction(action, snapshot)
    }

    private fun mapPayloadToAction(
        payload: LlmActionPayload,
        snapshot: ScreenSnapshot,
        goal: String = ""
    ): AgentAction {
        val sensitive = payload.sensitive == true
        val rawAct = payload.action.lowercase().trim()
        return when (rawAct) {
            "tap", "tap_element", "click" -> {
                val id = payload.som_id
                val initialNode = id?.let { target -> snapshot.nodes.firstOrNull { it.somId == target } }
                if (initialNode != null) {
                    val semantic = LiveTargetLockOn.verifyAndGroundSemanticTarget(
                        chosenNode = initialNode,
                        snapshot = snapshot,
                        targetText = payload.target_text.orEmpty(),
                        reason = payload.thought.ifBlank { payload.instruction.orEmpty() },
                        userUtterance = goal
                    )
                    val node = semantic.resolvedNode
                    if (semantic.wasCorrected) {
                        Log.w("SkydiveAgent", semantic.correctionNote)
                    }
                    val risk = FastPathEngine.classifyActionRisk(
                        text = node.displayLabel,
                        viewId = node.viewId,
                        reason = payload.thought,
                        isAggregatedCard = node.isAggregatedCard,
                        isUnlabeled = node.isUnlabeled,
                        packageName = snapshot.packageName
                    )
                    AgentAction.TapNode(
                        somId = node.somId,
                        label = "Ketuk \"${node.displayLabel}\"",
                        isSensitive = sensitive || risk != ActionRiskLevel.NONE
                    )
                } else if (payload.x != null && payload.y != null) {
                    AgentAction.TapNormalized(
                        xNorm = payload.x.coerceIn(0, 1000),
                        yNorm = payload.y.coerceIn(0, 1000),
                        label = payload.instruction ?: "Ketuk layar",
                        isSensitive = sensitive
                    )
                } else {
                    AgentAction.Wait(600L, label = "Menyesuaikan tampilan...")
                }
            }
            "tap_xy" -> AgentAction.TapNormalized(
                xNorm = (payload.x ?: payload.x1 ?: 500).coerceIn(0, 1000),
                yNorm = (payload.y ?: payload.y1 ?: 500).coerceIn(0, 1000),
                label = payload.instruction ?: "Ketuk koordinat (${payload.x ?: payload.x1},${payload.y ?: payload.y1})",
                isSensitive = sensitive
            )
            "long_press", "long_press_element" -> {
                val id = payload.som_id
                val node = id?.let { target -> snapshot.nodes.firstOrNull { it.somId == target } }
                val dur = (payload.duration_ms ?: 750).coerceIn(450, 2200).toLong()
                if (node != null) {
                    val risk = FastPathEngine.classifyActionRisk(
                        text = node.displayLabel,
                        viewId = node.viewId,
                        reason = payload.thought,
                        isAggregatedCard = node.isAggregatedCard,
                        isUnlabeled = node.isUnlabeled,
                        packageName = snapshot.packageName
                    )
                    AgentAction.LongPressNode(
                        somId = node.somId,
                        durationMs = dur,
                        label = "Tekan lama \"${node.displayLabel}\"",
                        isSensitive = sensitive || risk != ActionRiskLevel.NONE
                    )
                } else {
                    AgentAction.LongPressNormalized(
                        xNorm = (payload.x ?: payload.x1 ?: 500).coerceIn(0, 1000),
                        yNorm = (payload.y ?: payload.y1 ?: 500).coerceIn(0, 1000),
                        durationMs = dur,
                        label = payload.instruction ?: "Tekan lama layar",
                        isSensitive = sensitive
                    )
                }
            }
            "long_press_xy" -> AgentAction.LongPressNormalized(
                xNorm = (payload.x ?: payload.x1 ?: 500).coerceIn(0, 1000),
                yNorm = (payload.y ?: payload.y1 ?: 500).coerceIn(0, 1000),
                durationMs = (payload.duration_ms ?: 750).coerceIn(450, 2200).toLong(),
                label = payload.instruction ?: "Tekan lama (${payload.x ?: payload.x1},${payload.y ?: payload.y1})",
                isSensitive = sensitive
            )
            "double_tap", "double_tap_xy" -> {
                val id = payload.som_id
                val node = id?.let { target -> snapshot.nodes.firstOrNull { it.somId == target } }
                if (node != null) {
                    AgentAction.DoubleTapNode(node.somId, "Ketuk ganda \"${node.displayLabel}\"")
                } else {
                    AgentAction.DoubleTapNormalized(
                        xNorm = (payload.x ?: payload.x1 ?: 500).coerceIn(0, 1000),
                        yNorm = (payload.y ?: payload.y1 ?: 500).coerceIn(0, 1000),
                        label = payload.instruction ?: "Ketuk ganda"
                    )
                }
            }
            "drag_xy" -> {
                val sx = (payload.x ?: payload.x1 ?: 500).coerceIn(0, 1000)
                val sy = (payload.y ?: payload.y1 ?: 500).coerceIn(0, 1000)
                val ex = (payload.x2 ?: 500).coerceIn(0, 1000)
                val ey = (payload.y2 ?: 500).coerceIn(0, 1000)
                AgentAction.DragNormalized(
                    startXNorm = sx,
                    startYNorm = sy,
                    endXNorm = ex,
                    endYNorm = ey,
                    durationMs = (payload.duration_ms ?: 450).coerceIn(180, 1800).toLong(),
                    label = payload.instruction ?: "Seret ($sx,$sy)->($ex,$ey)"
                )
            }
            "pinch_zoom" -> {
                val zoomIn = payload.zoom_in ?: !(payload.direction?.lowercase()?.trim() in setOf("out", "zoom_out", "perkecil"))
                AgentAction.PinchZoom(
                    centerXNorm = (payload.x ?: 500).coerceIn(180, 820),
                    centerYNorm = (payload.y ?: 500).coerceIn(180, 820),
                    zoomIn = zoomIn,
                    spreadNorm = (payload.spread ?: 220).coerceIn(100, 360),
                    durationMs = (payload.duration_ms ?: 420).coerceIn(220, 1400).toLong(),
                    label = payload.instruction ?: if (zoomIn) "Zoom in (2 kursor)" else "Zoom out (2 kursor)"
                )
            }
            "action_batch", "run_action_batch" -> {
                val mapped = MultiCursorBatchGuard.mapSubStepsToActions(payload.steps.orEmpty(), snapshot)
                if (mapped.isNotEmpty()) {
                    AgentAction.ActionBatch(
                        steps = mapped,
                        allowAppChange = false,
                        label = payload.instruction ?: "Multi-Kursor (${mapped.size} aksi)"
                    )
                } else {
                    AgentAction.Wait(450L, label = "Langkah batch kosong")
                }
            }
            "deep_action" -> {
                val q = (payload.query ?: payload.text).orEmpty().trim()
                if (q.isBlank()) return AgentAction.Wait(350L, label = "Query deep_action kosong")
                val kind = when (payload.intent_kind?.lowercase()?.trim()) {
                    "youtube_search" -> DeepIntentKind.YOUTUBE_SEARCH
                    "spotify_search" -> DeepIntentKind.SPOTIFY_SEARCH
                    "maps_navigate" -> DeepIntentKind.MAPS_NAVIGATION
                    "maps_search" -> DeepIntentKind.MAPS_SEARCH
                    "play_store_search" -> DeepIntentKind.PLAY_STORE_SEARCH
                    "shopee_search" -> DeepIntentKind.SHOPEE_SEARCH
                    "tokopedia_search" -> DeepIntentKind.TOKOPEDIA_SEARCH
                    "open_url" -> DeepIntentKind.WEB_URL
                    "settings_page" -> DeepIntentKind.SETTINGS_PAGE
                    "whatsapp_chat" -> DeepIntentKind.WHATSAPP_CHAT
                    else -> DeepIntentKind.WEB_SEARCH
                }
                val safeUri = when (kind) {
                    DeepIntentKind.WEB_URL -> {
                        val cleaned = q.removePrefix("http://")
                        val candidate = if (cleaned.startsWith("https://", ignoreCase = true)) cleaned else "https://$cleaned"
                        if (Regex("^https://[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(/.*)?$").matches(candidate)) candidate
                        else return AgentAction.Wait(350L, label = "URL tidak valid ditolak keamanan")
                    }
                    DeepIntentKind.WHATSAPP_CHAT -> {
                        val base = if (q.startsWith("https://wa.me/", ignoreCase = true)) q
                        else {
                            val digits = q.filter { it.isDigit() }.let { d ->
                                if (d.startsWith("0")) "62" + d.drop(1) else d
                            }
                            if (digits.length >= 8) "https://wa.me/$digits"
                            else return AgentAction.Wait(350L, label = "Nomor WhatsApp tidak valid")
                        }
                        val msg = payload.message?.trim().orEmpty()
                        if (msg.isNotBlank() && !base.contains("text=")) {
                            "$base?text=${URLEncoder.encode(msg, "UTF-8")}"
                        } else base
                    }
                    else -> q
                }
                AgentAction.LaunchDeepIntent(kind, safeUri, payload.instruction ?: "Aksi cepat: $q")
            }
            "type", "type_text", "type_xy", "clear_text" -> {
                val isClear = rawAct == "clear_text" || payload.clear_only == true
                AgentAction.TypeText(
                    somId = payload.som_id,
                    text = payload.text.orEmpty(),
                    submit = payload.submit == true,
                    append = payload.append == true,
                    clearOnly = isClear,
                    xNorm = (payload.x ?: payload.x1)?.coerceIn(0, 1000),
                    yNorm = (payload.y ?: payload.y1)?.coerceIn(0, 1000),
                    label = if (isClear) "Hapus isi kolom" else "Ketik \"${payload.text.orEmpty().take(32)}\"",
                    isSensitive = sensitive
                )
            }
            "swipe", "scroll", "swipe_screen" -> {
                val dir = when (payload.direction?.lowercase()) {
                    "up" -> SwipeDirection.UP
                    "left" -> SwipeDirection.LEFT
                    "right" -> SwipeDirection.RIGHT
                    else -> SwipeDirection.DOWN
                }
                val distFrac = when (payload.amount?.lowercase()?.trim()) {
                    "short", "small", "sedikit" -> 0.28f
                    "long", "far", "jauh" -> 0.72f
                    else -> 0.50f
                }
                val rep = (payload.repeat ?: 1).coerceIn(1, 4)
                val pane = payload.pane?.lowercase()?.trim()?.takeIf { it in setOf("left", "right", "full") } ?: "full"
                AgentAction.Swipe(dir, "Geser ${dir.name.lowercase()}", distanceFraction = distFrac, repeat = rep, pane = pane)
            }
            "scroll_and_find" -> {
                val q = (payload.query ?: payload.text ?: payload.target_text).orEmpty().trim()
                val dir = when (payload.direction?.lowercase()) {
                    "up" -> SwipeDirection.UP
                    "left" -> SwipeDirection.LEFT
                    "right" -> SwipeDirection.RIGHT
                    else -> SwipeDirection.DOWN
                }
                val pane = payload.pane?.lowercase()?.trim()?.takeIf { it in setOf("left", "right", "full") } ?: "full"
                AgentAction.ScrollAndFind(
                    query = q,
                    direction = dir,
                    maxScrolls = (payload.max_scrolls ?: 5).coerceIn(1, 8),
                    tapWhenFound = payload.tap_when_found ?: true,
                    pane = pane,
                    label = "Cari & scroll '$q'"
                )
            }
            "key", "system_key", "press_key" -> {
                val k = payload.key?.lowercase()?.trim().orEmpty()
                when (k) {
                    "home" -> AgentAction.SystemKey(SystemKeyAction.HOME, "Tombol home")
                    "recents" -> AgentAction.SystemKey(SystemKeyAction.RECENTS, "Tombol recents")
                    "notifications" -> AgentAction.SystemKey(SystemKeyAction.NOTIFICATIONS, "Panel notifikasi")
                    "quick_settings" -> AgentAction.SystemKey(SystemKeyAction.QUICK_SETTINGS, "Panel cepat")
                    "back", "" -> AgentAction.SystemKey(SystemKeyAction.BACK, "Tombol kembali")
                    else -> AgentAction.PressKey(k, "Tombol $k")
                }
            }
            "device_control" -> mapDeviceControlPayload(payload, sensitive, goal)
            "open_app" -> {
                val pkg = payload.package_name?.takeIf { it.isNotBlank() }
                    ?: FastPathEngine.knownApps[payload.app_name?.lowercase().orEmpty()]?.first
                    ?: ""
                AgentAction.OpenApp(
                    packageName = pkg,
                    appName = payload.app_name ?: pkg.substringAfterLast('.'),
                    label = "Buka ${payload.app_name ?: pkg}"
                )
            }
            "guide", "guide_highlight" -> {
                val bounds = payload.som_id?.let { id ->
                    snapshot.nodes.firstOrNull { it.somId == id }?.boundsNorm
                } ?: if (payload.x != null && payload.y != null) {
                    NodeRect(
                        (payload.x - 45).coerceAtLeast(0),
                        (payload.y - 25).coerceAtLeast(0),
                        (payload.x + 45).coerceAtMost(1000),
                        (payload.y + 25).coerceAtMost(1000)
                    )
                } else null
                AgentAction.GuideHighlight(
                    somId = payload.som_id,
                    boundsNorm = bounds,
                    instruction = payload.instruction ?: payload.answer ?: "Ketuk area yang disorot"
                )
            }
            "wait", "wait_for_screen", "wait_moment" -> AgentAction.Wait(
                durationMs = (payload.duration_ms ?: 1100).coerceIn(250, 5000).toLong(),
                expectedText = payload.expected_text?.takeIf { it.isNotBlank() },
                label = payload.instruction ?: "Menunggu layar..."
            )
            "await_change", "wait_for_change", "await_user", "yield_turn" -> AgentAction.AwaitScreenChange(
                statusLabel = payload.instruction?.takeIf { it.isNotBlank() } ?: "Giliranmu!"
            )
            "draw_ink", "draw", "sketch" -> {
                val parsedStrokes = SkyInkStreamParser.parseStrokeMatrix(payload.draw_strokes.orEmpty())
                if (parsedStrokes.isEmpty()) {
                    AgentAction.Wait(450L, label = "Menyiapkan kanvas gambar...")
                } else {
                    AgentAction.DrawInk(
                        strokes = parsedStrokes,
                        canvasSomId = payload.canvas_som_id,
                        drawInAppCanvas = payload.draw_in_app == true || payload.canvas_som_id != null,
                        title = payload.instruction?.takeIf { it.isNotBlank() }
                            ?: payload.answer?.takeIf { it.isNotBlank() }
                            ?: "Menggambar ilustrasi (${parsedStrokes.size} goresan)"
                    )
                }
            }
            "handoff" -> AgentAction.RequestSecureHandoff(
                reason = payload.instruction ?: "Diperlukan konfirmasi manual pada layar keamanan."
            )
            "error" -> AgentAction.Wait(650L, label = payload.answer ?: "Mencoba ulang analisis layar...")
            "ask_user" -> AgentAction.AskUser(
                question = payload.instruction ?: payload.answer ?: payload.thought.ifBlank { "Bisa diperjelas maksudnya?" }
            )
            "done", "finished", "complete" -> AgentAction.Done(
                answer = payload.answer ?: payload.instruction ?: payload.thought.ifBlank { "Tugas selesai." }
            )
            else -> AgentAction.UnknownAction(rawAct)
        }
    }

    private fun mapDeviceControlPayload(payload: LlmActionPayload, sensitive: Boolean, goal: String = ""): AgentAction {
        val ctrl = payload.control?.lowercase()?.trim().orEmpty()
        // Never let an autonomous agent randomly hide the user's Sky Orb or disable Accessibility
        // unless the user explicitly asked for it!
        val lowerGoal = goal.lowercase()
        if (ctrl == "hide_orb" && !listOf("sembunyi", "tutup orb", "hilangkan orb", "hide orb", "hide sky").any { lowerGoal.contains(it) }) {
            return AgentAction.Wait(300L, label = "Mengabaikan hide_orb otomatis")
        }
        if (ctrl == "banking_mode" && !listOf("bank", "mbanking", "m-banking").any { lowerGoal.contains(it) }) {
            return AgentAction.Wait(300L, label = "Mengabaikan banking_mode otomatis")
        }
        val kind = when (ctrl) {
            "volume_up" -> DeviceControlKind.VOLUME_UP
            "volume_down" -> DeviceControlKind.VOLUME_DOWN
            "volume_set" -> DeviceControlKind.VOLUME_SET
            "volume_mute" -> DeviceControlKind.VOLUME_MUTE
            "volume_unmute" -> DeviceControlKind.VOLUME_UNMUTE
            "ringer_silent" -> DeviceControlKind.RINGER_SILENT
            "ringer_vibrate" -> DeviceControlKind.RINGER_VIBRATE
            "ringer_normal" -> DeviceControlKind.RINGER_NORMAL
            "media_play_pause" -> DeviceControlKind.MEDIA_PLAY_PAUSE
            "media_next" -> DeviceControlKind.MEDIA_NEXT
            "media_previous" -> DeviceControlKind.MEDIA_PREVIOUS
            "torch_on" -> DeviceControlKind.TORCH_ON
            "torch_off" -> DeviceControlKind.TORCH_OFF
            "torch_toggle" -> DeviceControlKind.TORCH_TOGGLE
            "screenshot" -> DeviceControlKind.TAKE_SCREENSHOT
            "lock_screen" -> DeviceControlKind.LOCK_SCREEN
            "quick_settings" -> DeviceControlKind.QUICK_SETTINGS
            "split_screen" -> DeviceControlKind.SPLIT_SCREEN
            "power_dialog" -> DeviceControlKind.POWER_DIALOG
            "rotation_on" -> DeviceControlKind.ROTATION_ON
            "rotation_off" -> DeviceControlKind.ROTATION_OFF
            "brightness_up" -> DeviceControlKind.BRIGHTNESS_UP
            "brightness_down" -> DeviceControlKind.BRIGHTNESS_DOWN
            "brightness_set" -> DeviceControlKind.BRIGHTNESS_SET
            "set_alarm" -> DeviceControlKind.SET_ALARM
            "set_timer" -> DeviceControlKind.SET_TIMER
            "show_alarms" -> DeviceControlKind.SHOW_ALARMS
            "show_timers" -> DeviceControlKind.SHOW_TIMERS
            "camera_photo" -> DeviceControlKind.OPEN_CAMERA_PHOTO
            "camera_video" -> DeviceControlKind.OPEN_CAMERA_VIDEO
            "camera_selfie" -> DeviceControlKind.OPEN_CAMERA_SELFIE
            "clipboard_copy" -> DeviceControlKind.CLIPBOARD_COPY
            "clipboard_read" -> DeviceControlKind.CLIPBOARD_READ
            "clipboard_paste" -> DeviceControlKind.CLIPBOARD_PASTE
            "calendar_event" -> DeviceControlKind.CREATE_CALENDAR_EVENT
            "share_text" -> DeviceControlKind.SHARE_TEXT
            "send_sms" -> DeviceControlKind.SEND_SMS
            "compose_email" -> DeviceControlKind.COMPOSE_EMAIL
            "open_wifi_panel" -> DeviceControlKind.OPEN_WIFI_PANEL
            "open_volume_panel" -> DeviceControlKind.OPEN_VOLUME_PANEL
            "open_bluetooth_settings" -> DeviceControlKind.OPEN_BLUETOOTH_SETTINGS
            "open_nfc_panel" -> DeviceControlKind.OPEN_NFC_PANEL
            "open_display_settings" -> DeviceControlKind.OPEN_DISPLAY_SETTINGS
            "open_airplane_settings" -> DeviceControlKind.OPEN_AIRPLANE_SETTINGS
            "open_hotspot_settings" -> DeviceControlKind.OPEN_HOTSPOT_SETTINGS
            "open_dnd_settings" -> DeviceControlKind.OPEN_DND_SETTINGS
            "dial" -> DeviceControlKind.DIAL_NUMBER
            "get_time" -> DeviceControlKind.GET_TIME_DATE
            "get_battery" -> DeviceControlKind.GET_BATTERY_STATUS
            "get_volume" -> DeviceControlKind.GET_VOLUME_STATUS
            "get_storage" -> DeviceControlKind.GET_STORAGE_STATUS
            "get_network" -> DeviceControlKind.GET_NETWORK_STATUS
            "hide_orb" -> DeviceControlKind.HIDE_ORB
            "move_orb" -> DeviceControlKind.MOVE_ORB
            "banking_mode" -> DeviceControlKind.BANKING_MODE
            "wifi_on" -> DeviceControlKind.WIFI_ON
            "wifi_off" -> DeviceControlKind.WIFI_OFF
            "bluetooth_on" -> DeviceControlKind.BLUETOOTH_ON
            "bluetooth_off" -> DeviceControlKind.BLUETOOTH_OFF
            "mobile_data_on" -> DeviceControlKind.MOBILE_DATA_ON
            "mobile_data_off" -> DeviceControlKind.MOBILE_DATA_OFF
            "dnd_on" -> DeviceControlKind.DND_ON
            "dnd_off" -> DeviceControlKind.DND_OFF
            "dark_mode_on" -> DeviceControlKind.DARK_MODE_ON
            "dark_mode_off" -> DeviceControlKind.DARK_MODE_OFF
            else -> return AgentAction.Wait(400L, label = payload.instruction ?: "Kontrol perangkat tidak dikenal")
        }
        val strArg = when (kind) {
            DeviceControlKind.VOLUME_UP,
            DeviceControlKind.VOLUME_DOWN,
            DeviceControlKind.VOLUME_SET,
            DeviceControlKind.VOLUME_MUTE,
            DeviceControlKind.VOLUME_UNMUTE -> payload.stream ?: "media"
            else -> payload.text
        }
        return AgentAction.DeviceControl(
            kind = kind,
            valueInt = payload.value,
            secondaryInt = payload.minutes,
            valueStr = strArg,
            label = payload.instruction ?: "Kontrol: $ctrl",
            isSensitive = sensitive
        )
    }

    companion object {
        fun isPureKnowledgeQuestion(command: String): Boolean {
            val lower = command.lowercase().trim()
            val uiOrActionMarkers = listOf(
                "buka ", "open ", "klik ", "tap ", "tekan ", "geser ", "scroll ", "ketik ", "tulis ",
                "posting ", "post ", "kirim ", "balas ", "putar ", "mainkan ", "play ", "cari ",
                "search ", "tunjukkan ", "show ", "atur ", "ubah ", "nyalakan ", "matikan ",
                "naikkan ", "naikan ", "turunkan ", "kecilkan ", "besarkan ", "pasang ",
                "volume", "suara", "senter", "flashlight", "alarm", "timer", "kecerahan",
                "brightness", "screenshot", "wifi", "wi-fi", "bluetooth", "baterai",
                "penyimpanan", "storage", "memori", "jaringan", "clipboard", "rotasi",
                "hotspot", "mode gelap", "mode pesawat", "kalender", "jadwal", "kamera",
                "selfie", "navigasi", "rute", "sms", "email", "salin ", "copy ", "tempel",
                "di layar", "layar ini", "menu ini", "foto ini", "gambar ini", "halaman ini",
                "on this screen", "this menu", "this photo", "di hp", "kalkulator", "maps",
                "youtube", "spotify", "instagram", "tokopedia", "shopee", "whatsapp", "gmail", "chrome"
            )
            if (uiOrActionMarkers.any { lower.contains(it) }) return false
            val questionStarters = listOf(
                "jelaskan", "apa itu", "apa beda", "apa perbedaan", "bedanya", "perbedaan",
                "siapa ", "kapan ", "mengapa ", "kenapa ", "bagaimana cara ", "artinya ",
                "terjemahkan ", "translate ", "explain ", "what is ", "what's the difference",
                "who is ", "why ", "how does "
            )
            return questionStarters.any { lower.startsWith(it) || lower.contains(" $it") }
        }
        fun wantsFloatingPaperDrawing(goal: String): Boolean {
            val lower = goal.lowercase()
            val hasDrawVerb = listOf("gambar", "gambarkan", "lukis", "sketsa", "ilustrasi", "draw ", "sketch ", "doodle ", "illustrate ")
                .any { lower.contains(it) }
            if (!hasDrawVerb) return false
            val inAppCanvas = listOf("samsung notes", "di notes", "di catatan", "di kanvas", "in notes", "on canvas", "instagram", "di story")
                .any { lower.contains(it) }
            return !inAppCanvas
        }
    }

    private fun buildCloudClient(
        cfg: AgentConfig,
        provider: CloudProvider,
        tier: ExecutionTier,
        forceLowEffort: Boolean = false,
        effortOverride: String? = null,
        deepThinking: Boolean = false
    ): LlmClient? {
        if (!cfg.enableCloudBrain) return null
        if (!cfg.hasCredentialsFor(provider)) return null

        val modelId = cfg.resolvedModelFor(provider)
        val baseUrl = cfg.baseUrlFor(provider)

        if (provider == CloudProvider.CHATGPT_OAUTH) {
            val oauthMgr = runCatching { SkydiveApp.instance.chatGptOAuthManager }.getOrNull() ?: return null
            if (!oauthMgr.hasValidAccountConfigured) return null
            val prewarm = runCatching { SkydiveApp.instance.realtimePrewarmChannel }.getOrNull()
            return ChatGptResponsesClient(
                oauthManager = oauthMgr,
                modelId = modelId,
                tier = tier,
                reasoningEffort = when {
                    effortOverride != null -> effortOverride
                    forceLowEffort -> "low"
                    else -> null
                },
                realtimeChannel = prewarm
            )
        }

        val key = cfg.apiKeyFor(provider)
        if (key.isBlank()) return null

        val resolvedGlmEffort = when {
            effortOverride != null -> effortOverride
            forceLowEffort -> "low"
            cfg.glmReasoningEffort == "auto" -> "low"
            else -> cfg.glmReasoningEffort
        }

        return when (provider) {
            CloudProvider.CHATGPT_OAUTH -> null
            CloudProvider.GEMINI -> GeminiClient(
                baseUrl = baseUrl,
                apiKey = key,
                modelId = modelId,
                tier = tier,
                deepThinking = deepThinking
            )
            CloudProvider.ZAI_GLM -> OpenAiCompatibleClient(
                baseUrl = baseUrl,
                apiKey = key,
                modelId = modelId,
                tier = tier,
                isLocal = false,
                reasoningEffort = resolvedGlmEffort
            )
            CloudProvider.OPENAI, CloudProvider.OPENROUTER -> OpenAiCompatibleClient(
                baseUrl = baseUrl,
                apiKey = key,
                modelId = modelId,
                tier = tier,
                isLocal = false
            )
        }
    }
}
