package com.skydive.fold.ui.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.live.LiveConnectionStatus
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.perception.SkyInkController
import com.skydive.fold.core.routing.AgentPhase
import com.skydive.fold.ui.components.SkyFloatingSketchpadCard
import com.skydive.fold.ui.components.SkyMascotOrbAvatar
import com.skydive.fold.ui.components.SkyMood
import com.skydive.fold.ui.theme.SkydiveColors
import com.skydive.fold.ui.theme.SkydiveIcons
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * WINDOW A: Ultra-minimalist FIXED 64dp Skydive Floating Orb (ZERO text inside this window ->
 * 100% locked position, NEVER shifts or jumps when captions appear/disappear!).
 * Touch gestures (Tap, 420ms Long-Press Quick Drawer, and 120Hz 1:1 raw-screen Drag) are handled
 * natively by a single unified View.OnTouchListener in SkydiveAccessibilityService so tap and
 * drag NEVER fight each other in Compose pointerInput!
 */
@Composable
fun OverlayOrbOnly() {
    val orchestrator = SkydiveApp.instance.orchestrator
    val voice = SkydiveApp.instance.voiceController
    val liveEngine = SkydiveApp.instance.liveEngine

    val orbAgentState by remember {
        orchestrator.uiState
            .map { it.phase to it.mode }
            .distinctUntilChanged()
    }.collectAsState(initial = orchestrator.uiState.value.let { it.phase to it.mode })
    val agentPhase = orbAgentState.first
    val agentMode = orbAgentState.second

    val liveStatus by remember {
        liveEngine.state
            .map { it.status }
            .distinctUntilChanged()
    }.collectAsState(initial = liveEngine.state.value.status)

    val handsFreeOn by voice.handsFreeEnabled.collectAsState()
    val isListening by voice.isListening.collectAsState()

    val isLiveActive = liveStatus != LiveConnectionStatus.DISCONNECTED && liveStatus != LiveConnectionStatus.ERROR
    val isLiveSpeaking = liveStatus == LiveConnectionStatus.SPEAKING
    val isWorking = agentPhase == AgentPhase.THINKING || agentPhase == AgentPhase.ACTING ||
        liveStatus == LiveConnectionStatus.CONNECTING || liveStatus == LiveConnectionStatus.ACTING

    // Smooth GPU-interpolated audio amplitude driven inside LaunchedEffect (ZERO recompositions per audio tick!)
    val smoothAudio = remember { Animatable(0f) }
    val activeAudioFlow: StateFlow<Float>? = when {
        liveStatus == LiveConnectionStatus.SPEAKING -> liveEngine.aiSpeechLevel
        liveStatus == LiveConnectionStatus.LISTENING -> liveEngine.micLevel
        handsFreeOn && isListening && !isWorking -> voice.audioLevel
        else -> null
    }
    LaunchedEffect(activeAudioFlow, isLiveSpeaking) {
        if (activeAudioFlow == null) {
            smoothAudio.animateTo(0f, tween(160))
            return@LaunchedEffect
        }
        activeAudioFlow.collectLatest { raw ->
            val target = if (isLiveSpeaking) raw.coerceAtLeast(0.22f) else raw
            smoothAudio.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = 0.62f,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
        }
    }

    val inkSession by SkyInkController.session.collectAsState()
    val currentMood = SkyMood.resolve(
        phase = agentPhase,
        liveStatus = liveStatus,
        handsFreeOn = handsFreeOn,
        isDrawingInk = inkSession?.isStreaming == true
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(64.dp)
    ) {
        SkyMascotOrbAvatar(
            mood = currentMood,
            isActiveOrListening = handsFreeOn || isLiveActive,
            isSpinningWork = isWorking || inkSession?.isStreaming == true,
            isError = agentPhase == AgentPhase.ERROR || liveStatus == LiveConnectionStatus.ERROR,
            audioLevelProvider = { smoothAudio.value },
            size = 58.dp
        )
    }
}

/**
 * WINDOW B: Detached Center Floating Caption & Quick-Drawer HUD.
 * Lives in its OWN WindowManager layer centered on screen so showing/hiding text NEVER moves the Orb!
 * - Passive subtitle captions are 100% touch-transparent (FLAG_NOT_TOUCHABLE) so scrolling works right through them.
 * - Confirmation dialogs, FLAG_SECURE handoffs, and the Long-Press Quick Drawer automatically enable touch/keyboard.
 */
@Composable
fun OverlayCaptionAndDrawerHud(
    showQuickDrawerFlow: StateFlow<Boolean>,
    onDismissQuickDrawer: () -> Unit,
    onHudWindowModeChanged: (touchable: Boolean, focusable: Boolean) -> Unit,
    onHideOrb: () -> Unit,
    onEnterBankingMode: () -> Unit = {}
) {
    val orchestrator = SkydiveApp.instance.orchestrator
    val liveEngine = SkydiveApp.instance.liveEngine
    val configStore = SkydiveApp.instance.configStore
    val liveToggleConfig by remember {
        configStore.config
            .map { it.geminiApiKey.isNotBlank() to it.enableGeminiLive }
            .distinctUntilChanged()
    }.collectAsState(initial = configStore.config.value.let { it.geminiApiKey.isNotBlank() to it.enableGeminiLive })
    val hasGeminiKey = liveToggleConfig.first
    val enableGeminiLive = liveToggleConfig.second
    val uiState by orchestrator.uiState.collectAsState()
    val liveState by liveEngine.state.collectAsState()
    val showQuickInput by showQuickDrawerFlow.collectAsState()
    val inkSession by SkyInkController.session.collectAsState()
    val activeBrainName by remember {
        configStore.config
            .map { it.effectiveAutonomousProvider.displayName }
            .distinctUntilChanged()
    }.collectAsState(initial = configStore.config.value.effectiveAutonomousProvider.displayName)

    var textCommand by remember { mutableStateOf("") }

    val isLiveActive = liveState.isActive
    val isLiveError = liveState.status == LiveConnectionStatus.ERROR && liveState.errorMessage.isNotBlank()
    val isLiveSpeaking = liveState.status == LiveConnectionStatus.SPEAKING
    val isWorking = uiState.phase == AgentPhase.THINKING || uiState.phase == AgentPhase.ACTING ||
        liveState.status == LiveConnectionStatus.CONNECTING || liveState.status == LiveConnectionStatus.ACTING
    val liveConfirm = liveState.pendingConfirmation
    val needsInteraction = liveConfirm != null ||
        inkSession != null ||
        uiState.phase == AgentPhase.AWAITING_CONFIRMATION ||
        uiState.phase == AgentPhase.SECURE_HANDOFF

    // Never hide sensitive confirmation or FLAG_SECURE handoff behind the Quick Drawer
    LaunchedEffect(needsInteraction) {
        if (needsInteraction && showQuickInput) {
            onDismissQuickDrawer()
        }
    }

    // Smart reading-time auto-clear for Classic mode replies
    LaunchedEffect(uiState.phase, uiState.detailMessage, uiState.statusHeadline, isLiveActive) {
        if (!isLiveActive && (uiState.phase == AgentPhase.DONE || uiState.phase == AgentPhase.ERROR)) {
            val textLen = uiState.detailMessage.ifBlank { uiState.statusHeadline }.length
            val readDelayMs = when {
                uiState.phase == AgentPhase.ERROR -> 6500L
                textLen >= 55 -> 12_000L
                else -> 4200L
            }
            delay(readDelayMs)
            orchestrator.clearTransientMessage()
        }
    }

    // Auto-fade Live caption, user transcript, AND Live ERROR cleanly so passive HUD never lingers!
    LaunchedEffect(liveState.status, liveState.aiTranscript, liveState.userTranscript, liveState.errorMessage, liveState.isAutonomousTaskActive) {
        if (liveState.isAutonomousTaskActive) return@LaunchedEffect
        if (liveState.status == LiveConnectionStatus.LISTENING && liveState.aiTranscript.isNotBlank()) {
            val len = liveState.aiTranscript.length
            val fadeMs = when {
                len <= 10 -> 1800L
                len >= 55 -> 6000L
                else -> 3600L
            }
            delay(fadeMs)
            liveEngine.clearTransientTranscript()
        } else if (liveState.status == LiveConnectionStatus.LISTENING && liveState.userTranscript.isNotBlank()) {
            delay(2800L)
            liveEngine.clearTransientTranscript()
        } else if (liveState.status == LiveConnectionStatus.ERROR && liveState.errorMessage.isNotBlank()) {
            delay(6500L)
            liveEngine.clearTransientTranscript()
        }
    }

    // 120Hz zero-recomposition-storm Auto-Countdown progress bar + 1Hz text ticker
    val countdownProgress = remember { Animatable(1f) }
    var countdownDisplaySec by remember { mutableIntStateOf(3) }
    LaunchedEffect(liveConfirm?.startedAtMs, liveConfirm?.isAutoCountdown, liveConfirm?.totalMs) {
        val confirm = liveConfirm
        if (confirm != null && confirm.isAutoCountdown && confirm.totalMs > 0L) {
            val now = System.currentTimeMillis()
            val rem = confirm.remainingMsAt(now)
            val startFrac = (rem.toFloat() / confirm.totalMs.toFloat()).coerceIn(0f, 1f)
            countdownDisplaySec = confirm.secondsLeftAt(now)
            countdownProgress.snapTo(startFrac)
            countdownProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = rem.toInt().coerceAtLeast(16), easing = LinearEasing)
            )
        } else {
            countdownProgress.snapTo(1f)
        }
    }
    LaunchedEffect(liveConfirm?.startedAtMs, liveConfirm?.isAutoCountdown) {
        val confirm = liveConfirm ?: return@LaunchedEffect
        if (!confirm.isAutoCountdown) return@LaunchedEffect
        while (true) {
            val now = System.currentTimeMillis()
            val sec = confirm.secondsLeftAt(now)
            if (sec != countdownDisplaySec) countdownDisplaySec = sec
            if (confirm.remainingMsAt(now) <= 0L) break
            delay(200L)
        }
    }

    // Update separate WindowManager touchability & keyboard focus cleanly
    LaunchedEffect(showQuickInput, needsInteraction, isLiveError) {
        onHudWindowModeChanged(
            showQuickInput || needsInteraction || isLiveError,
            showQuickInput
        )
    }

    val activeCaptionText = remember(
        liveState,
        countdownDisplaySec,
        uiState.phase,
        uiState.liveTranscript,
        uiState.statusHeadline,
        uiState.detailMessage
    ) {
        when {
            liveConfirm != null ->
                if (liveConfirm.isAutoCountdown) "${liveConfirm.title} dalam $countdownDisplaySec dtk"
                else liveConfirm.title
            uiState.phase == AgentPhase.SECURE_HANDOFF ->
                uiState.handoffReason ?: "Selesaikan layar aman secara manual"
            liveState.status == LiveConnectionStatus.CONNECTING ->
                liveState.toolStatus.ifBlank { "Menghubungkan..." }
            liveState.isActive && liveState.transientNotice.isNotBlank() ->
                liveState.transientNotice
            liveState.isAutonomousTaskActive && liveState.toolStatus.isNotBlank() ->
                liveState.toolStatus
            liveState.status == LiveConnectionStatus.ACTING && liveState.toolStatus.isNotBlank() ->
                liveState.toolStatus
            liveState.isActive && liveState.aiTranscript.isNotBlank() ->
                liveState.aiTranscript
            liveState.isActive && liveState.userTranscript.isNotBlank() ->
                liveState.userTranscript
            liveState.status == LiveConnectionStatus.ERROR && liveState.errorMessage.isNotBlank() ->
                liveState.errorMessage
            liveState.isActive -> ""
            uiState.liveTranscript.isNotBlank() -> uiState.liveTranscript
            uiState.phase == AgentPhase.THINKING || uiState.phase == AgentPhase.ACTING ->
                uiState.statusHeadline
            uiState.phase == AgentPhase.DONE ->
                uiState.detailMessage.ifBlank { uiState.statusHeadline }
            uiState.phase == AgentPhase.GUIDING ->
                uiState.detailMessage.ifBlank { uiState.statusHeadline }
            uiState.phase == AgentPhase.ERROR ->
                uiState.detailMessage.ifBlank { uiState.statusHeadline }
            uiState.phase == AgentPhase.AWAITING_CONFIRMATION ->
                uiState.pendingConfirmation?.let {
                    if (it.secondsRemaining > 0) "${it.description} (${it.secondsRemaining}s)"
                    else "${it.description} · Ketuk Lanjut / Batal"
                } ?: ""
            else -> ""
        }
    }

    val showCaption = activeCaptionText.isNotBlank() || liveConfirm != null ||
        uiState.phase == AgentPhase.AWAITING_CONFIRMATION ||
        uiState.phase == AgentPhase.SECURE_HANDOFF
    val pillMood = SkyMood.resolve(
        phase = uiState.phase,
        liveStatus = liveState.status,
        handsFreeOn = isLiveActive,
        isDrawingInk = inkSession?.isStreaming == true
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(horizontal = 18.dp)
    ) {
        // =========================================================================
        // 1. PIP-STYLE COZY VELVET-PLUM FLOATING PILL (Independent of Orb!)
        // =========================================================================
        AnimatedVisibility(
            visible = showCaption && !showQuickInput,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 6 },
            exit = fadeOut(tween(220)) + slideOutVertically(tween(180)) { -it / 6 }
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .widthIn(min = 160.dp, max = 336.dp)
                    .heightIn(max = 236.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(SkydiveColors.PillBackground)
                    .border(1.dp, SkydiveColors.PillBorder, RoundedCornerShape(28.dp))
                    .then(
                        if (isLiveError) Modifier.clickable { liveEngine.clearTransientTranscript() }
                        else Modifier
                    )
                    .padding(start = 10.dp, end = 16.dp, top = 9.dp, bottom = 10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                ) {
                    val isShowingNotice = liveConfirm == null && liveState.isActive && liveState.transientNotice.isNotBlank()
                    val isShowingAutonomous = liveConfirm == null && !isShowingNotice && liveState.isAutonomousTaskActive
                    val isShowingTool = liveConfirm == null && !isShowingNotice && !isShowingAutonomous &&
                        liveState.status == LiveConnectionStatus.ACTING && liveState.toolStatus.isNotBlank()
                    val isShowingUser = liveConfirm == null && !isShowingNotice && !isShowingAutonomous && !isShowingTool &&
                        liveState.isActive && liveState.aiTranscript.isBlank() && liveState.userTranscript.isNotBlank()

                    // Cute 36dp Fluffy Sky mascot avatar on the left of the Pip-style pill!
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(SkydiveColors.PillSurface)
                            .border(1.dp, Color(0x36C6B9FF), CircleShape)
                    ) {
                        Image(
                            painter = painterResource(id = pillMood.drawableRes),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(32.dp)
                        )
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        val subtitleLabel = when {
                            liveConfirm != null -> if (liveConfirm.isAutoCountdown) "Konfirmasi Cepat" else "Konfirmasi Keamanan"
                            uiState.phase == AgentPhase.SECURE_HANDOFF -> "Layar Aman · Manual"
                            isShowingAutonomous -> "Sky · $activeBrainName"
                            isShowingTool -> "Sky · Menjalankan Aksi"
                            isShowingUser -> "Kamu Berbicara"
                            isLiveSpeaking -> "Sky Menjawab"
                            isLiveError || uiState.phase == AgentPhase.ERROR -> "Sky · Info Kendala"
                            uiState.phase == AgentPhase.THINKING || uiState.phase == AgentPhase.ACTING -> "Sky · $activeBrainName"
                            else -> "Sky · ${pillMood.badgeText}"
                        }
                        Text(
                            text = subtitleLabel,
                            color = Color(0xFFCFC7FF),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = activeCaptionText,
                            color = Color(0xFFFFFDF9),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 18.5.sp,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Start
                        )
                    }
                }

                // Live 2-Tier Smart Safety Gate Pill (120Hz GPU-drawn Auto-Countdown OR Hard-Confirm)
                if (liveConfirm != null) {
                    if (liveConfirm.isAutoCountdown) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(999.dp))
                        ) {
                            drawRect(color = Color(0x28FFFFFF))
                            val frac = countdownProgress.value.coerceIn(0.01f, 1f)
                            drawRect(
                                color = SkydiveColors.Sky,
                                size = Size(size.width * frac, size.height)
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MiniChip(
                            label = if (liveConfirm.isAutoCountdown) "Sekarang" else "Lanjut",
                            tint = SkydiveColors.Emerald,
                            modifier = Modifier.weight(1f),
                            onClick = { liveEngine.resolveLiveConfirmation(true) }
                        )
                        MiniChip(
                            label = "Batal",
                            tint = SkydiveColors.Rose,
                            modifier = Modifier.weight(1f),
                            onClick = { liveEngine.resolveLiveConfirmation(false) }
                        )
                    }
                }

                // Inline minimal confirmation buttons (only on sensitive actions in Classic mode)
                if (liveConfirm == null && uiState.phase == AgentPhase.AWAITING_CONFIRMATION) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MiniChip(
                            label = "Lanjut",
                            tint = SkydiveColors.Emerald,
                            modifier = Modifier.weight(1f),
                            onClick = { orchestrator.confirmPendingAction(true) }
                        )
                        MiniChip(
                            label = "Batal",
                            tint = SkydiveColors.Rose,
                            modifier = Modifier.weight(1f),
                            onClick = { orchestrator.confirmPendingAction(false) }
                        )
                    }
                }

                // Inline minimal FLAG_SECURE handoff buttons
                if (uiState.phase == AgentPhase.SECURE_HANDOFF) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MiniChip(
                            label = "Selesai · Lanjut",
                            tint = SkydiveColors.Sky,
                            modifier = Modifier.weight(1f),
                            onClick = { orchestrator.resumeFromSecureHandoff() }
                        )
                        MiniChip(
                            label = "Tutup",
                            tint = SkydiveColors.Rose,
                            onClick = { orchestrator.stop("") }
                        )
                    }
                }
            }
        }

        // =========================================================================
        // 1B. FLOATING LIVE INK SKETCHPAD PAPER (Freedive / Pip style!)
        // =========================================================================
        val activeInk = inkSession
        AnimatedVisibility(
            visible = activeInk != null && !showQuickInput,
            enter = fadeIn(tween(200)) + slideInVertically(tween(220)) { it / 8 },
            exit = fadeOut(tween(180))
        ) {
            if (activeInk != null) {
                SkyFloatingSketchpadCard(session = activeInk)
            }
        }

        // =========================================================================
        // 2. CENTERED LONG-PRESS QUICK DRAWER (Cozy Pip-Night Velvet Plum!)
        // =========================================================================
        AnimatedVisibility(
            visible = showQuickInput,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 6 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 6 }
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .widthIn(min = 268.dp, max = 324.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(SkydiveColors.PillBackground)
                    .border(1.dp, SkydiveColors.PillBorder, RoundedCornerShape(26.dp))
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyUp &&
                            keyEvent.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_BACK
                        ) {
                            onDismissQuickDrawer()
                            true
                        } else {
                            false
                        }
                    }
                    .padding(12.dp)
            ) {
                // Compact wrap-safe header so buttons NEVER overflow on 6.5" Z Fold 7 Cover screen!
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (hasGeminiKey) {
                            MiniChip(
                                label = if (enableGeminiLive) "Live ON" else "Classic",
                                tint = if (enableGeminiLive) SkydiveColors.Emerald else SkydiveColors.Sky,
                                onClick = {
                                    val next = !enableGeminiLive
                                    configStore.update { it.copy(enableGeminiLive = next) }
                                    if (!next && isLiveActive) liveEngine.stopSession("Pindah ke mode Classic")
                                }
                            )
                        }
                        MiniChip(
                            label = "m-Banking",
                            tint = SkydiveColors.Amber,
                            onClick = {
                                onDismissQuickDrawer()
                                onEnterBankingMode()
                            }
                        )
                        MiniChip(
                            label = "Tutup Orb",
                            tint = SkydiveColors.Rose,
                            onClick = {
                                onDismissQuickDrawer()
                                onHideOrb()
                            }
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1F1F28))
                            .clickable { onDismissQuickDrawer() }
                    ) {
                        Icon(
                            imageVector = SkydiveIcons.Close,
                            contentDescription = "Tutup Drawer",
                            tint = Color(0xFFA1A1AA),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MiniModeToggle(
                        label = "Action",
                        icon = SkydiveIcons.TouchApp,
                        selected = uiState.mode == AgentMode.ACTION,
                        onClick = { orchestrator.setMode(AgentMode.ACTION) }
                    )
                    MiniModeToggle(
                        label = "Guidance",
                        icon = SkydiveIcons.Visibility,
                        selected = uiState.mode == AgentMode.GUIDANCE,
                        onClick = { orchestrator.setMode(AgentMode.GUIDANCE) }
                    )
                }

                // Recap of last answer so user can always re-read it after auto-fade
                if (uiState.lastAnswer.isNotBlank()) {
                    Text(
                        text = uiState.lastAnswer,
                        color = Color(0xFFD4D4D8),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF181820))
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF1A1A22))
                        .padding(start = 12.dp, end = 5.dp, top = 5.dp, bottom = 5.dp)
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (textCommand.isEmpty()) {
                            Text(
                                text = when {
                                    isLiveActive -> "Ketik ke sesi Live..."
                                    isWorking -> "Arahkan AI (steering)..."
                                    else -> "Ketik perintah..."
                                },
                                color = Color(0xFF71717A),
                                fontSize = 13.sp
                            )
                        }
                        BasicTextField(
                            value = textCommand,
                            onValueChange = { textCommand = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                            cursorBrush = SolidColor(SkydiveColors.Sky),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (textCommand.isNotBlank()) {
                                        val cmd = textCommand
                                        textCommand = ""
                                        onDismissQuickDrawer()
                                        if (isLiveActive) liveEngine.sendUserText(cmd) else orchestrator.submitCommand(cmd)
                                    }
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(if (textCommand.isNotBlank()) SkydiveColors.Sky else Color(0xFF272732))
                            .clickable(enabled = textCommand.isNotBlank()) {
                                val cmd = textCommand
                                textCommand = ""
                                onDismissQuickDrawer()
                                if (isLiveActive) liveEngine.sendUserText(cmd) else orchestrator.submitCommand(cmd)
                            }
                    ) {
                        Icon(
                            imageVector = SkydiveIcons.Send,
                            contentDescription = "Kirim",
                            tint = if (textCommand.isNotBlank()) Color(0xFF04131A) else Color(0xFF71717A),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Pure GPU-drawn cute minimalist "Sky Spirit" companion orb (locked 120Hz, 0 relayouts):
 * - OFF / Idle: calm motionless obsidian pebble with serene closed sleeping eyes (◡  ◡).
 * - Listening (Hands-Free ON): organic liquid pastel aura (Sky -> Lavender -> Pink) pulsing in sync
 *   with live voice RMS + wide awake blinking eyes + tiny rosy blush dots when hearing your voice!
 * - Thinking / Acting: silky 120Hz rotating comet ring + curious glancing eyes reading the screen.
 * - Done: adorable happy smiling eyes (^  ^) in soft emerald-sky glow.
 */
@Composable
private fun SkydiveLivingOrbCanvas(
    phase: AgentPhase,
    handsFreeActive: Boolean,
    audioLevelProvider: () -> Float,
    isGuidanceMode: Boolean,
    isAiSpeaking: Boolean = false
) {
    val isSpinning = phase == AgentPhase.THINKING || phase == AgentPhase.ACTING
    val isListeningMorph = handsFreeActive && !isSpinning
    val isHappyDone = phase == AgentPhase.DONE

    // Only run InfiniteTransition while active (zero battery/GPU waste when off & sleeping!)
    // Keep State<Float> references WITHOUT reading .value in composition -> ZERO 120Hz recompositions!
    val zeroState = remember { mutableFloatStateOf(0f) }
    val spinAngleState: State<Float>
    val breathPhaseState: State<Float>
    if (isSpinning || isListeningMorph) {
        val infinite = rememberInfiniteTransition(label = "skySpiritMotion")
        spinAngleState = infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "spin"
        )
        breathPhaseState = infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "breath"
        )
    } else {
        spinAngleState = zeroState
        breathPhaseState = zeroState
    }

    // Natural cute periodic blink while listening (read inside draw phase!)
    val isBlinkingState = remember { mutableStateOf(false) }
    LaunchedEffect(isListeningMorph) {
        if (!isListeningMorph) {
            isBlinkingState.value = false
            return@LaunchedEffect
        }
        while (true) {
            delay(3600L)
            isBlinkingState.value = true
            delay(135L)
            isBlinkingState.value = false
        }
    }

    val accent = when {
        phase == AgentPhase.ERROR -> SkydiveColors.Rose
        isAiSpeaking -> Color(0xFFF472B6)
        isHappyDone -> SkydiveColors.Emerald
        phase == AgentPhase.AWAITING_CONFIRMATION ||
            phase == AgentPhase.SECURE_HANDOFF ||
            isGuidanceMode -> SkydiveColors.Amber
        else -> SkydiveColors.Sky
    }
    val lavender = Color(0xFFA78BFA)
    val blushPink = Color(0xFFF472B6)

    // Reusable Path instances so 120Hz draws allocate ZERO native Skia Paths per frame!
    val morphPath = remember { Path() }
    val errorPath = remember { Path() }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val baseRadius = size.minDimension * 0.305f

        when {
            // =====================================================================
            // STATE A: THINKING / ACTING — Silky rotating comet ring + curious eyes
            // =====================================================================
            isSpinning -> {
                val spinAngle = spinAngleState.value
                val breathPhase = breathPhaseState.value
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.28f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = baseRadius * 1.56f
                    ),
                    radius = baseRadius * 1.56f,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    color = Color(0xEE0D0E14),
                    radius = baseRadius,
                    center = Offset(cx, cy)
                )
                // Silky swept luminous comet arc
                rotate(degrees = spinAngle, pivot = Offset(cx, cy)) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            0.0f to Color.Transparent,
                            0.38f to lavender.copy(alpha = 0.5f),
                            0.78f to accent,
                            1.0f to Color.White,
                            center = Offset(cx, cy)
                        ),
                        startAngle = 0f,
                        sweepAngle = 295f,
                        useCenter = false,
                        topLeft = Offset(cx - baseRadius, cy - baseRadius),
                        size = Size(baseRadius * 2f, baseRadius * 2f),
                        style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                // Cute curious glancing eyes looking around as it inspects the screen
                val lookX = sin(breathPhase) * baseRadius * 0.16f
                val lookY = -baseRadius * 0.08f + cos(breathPhase * 2f) * baseRadius * 0.05f
                val eyeSpacing = baseRadius * 0.30f
                val eyeRadius = baseRadius * 0.125f

                drawCircle(
                    color = Color.White,
                    radius = eyeRadius,
                    center = Offset(cx - eyeSpacing + lookX, cy + lookY)
                )
                drawCircle(
                    color = Color.White,
                    radius = eyeRadius * 1.12f, // playful curious asymmetry!
                    center = Offset(cx + eyeSpacing + lookX, cy + lookY)
                )
                // Tiny bright sky specular glint inside each eye
                drawCircle(
                    color = accent,
                    radius = eyeRadius * 0.42f,
                    center = Offset(cx - eyeSpacing + lookX + 1.5f, cy + lookY - 1.5f)
                )
                drawCircle(
                    color = accent,
                    radius = eyeRadius * 0.42f,
                    center = Offset(cx + eyeSpacing + lookX + 1.5f, cy + lookY - 1.5f)
                )
            }

            // =====================================================================
            // STATE B: LISTENING / HANDS-FREE ON — Bouncy pastel blob + cute awake eyes + blush!
            // =====================================================================
            isListeningMorph -> {
                val breathPhase = breathPhaseState.value
                val audioLevel = audioLevelProvider()
                val isBlinking = isBlinkingState.value
                val idleBreath = (sin(breathPhase) * 0.5f + 0.5f) * 0.12f
                val voiceBoost = audioLevel * 0.38f
                val haloRadius = baseRadius * (1.24f + idleBreath + voiceBoost)

                // Soft pastel Sky -> Lavender -> Pink voice aura
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accent.copy(alpha = 0.34f + audioLevel * 0.22f),
                            lavender.copy(alpha = 0.18f + audioLevel * 0.14f),
                            Color.Transparent
                        ),
                        center = Offset(cx, cy),
                        radius = haloRadius * 1.14f
                    ),
                    radius = haloRadius * 1.14f,
                    center = Offset(cx, cy)
                )

                // Cute squishy organic jelly contour pulsing with voice amplitude
                morphPath.reset()
                val steps = 52
                val wobbleAmp = baseRadius * (0.04f + audioLevel * 0.145f)
                for (i in 0..steps) {
                    val theta = (i.toFloat() / steps) * (2.0 * PI).toFloat()
                    val h1 = sin(3f * theta + breathPhase) * wobbleAmp
                    val h2 = cos(2f * theta - breathPhase * 1.25f) * (wobbleAmp * 0.6f)
                    val r = baseRadius * (1.0f + idleBreath * 0.4f + audioLevel * 0.15f) + h1 + h2
                    val px = cx + cos(theta) * r
                    val py = cy + sin(theta) * r
                    if (i == 0) morphPath.moveTo(px, py) else morphPath.lineTo(px, py)
                }
                morphPath.close()

                drawPath(path = morphPath, color = Color(0xEE0D0F18))
                drawPath(
                    path = morphPath,
                    brush = Brush.linearGradient(
                        colors = listOf(accent, lavender, blushPink.copy(alpha = 0.85f)),
                        start = Offset(cx - baseRadius, cy - baseRadius),
                        end = Offset(cx + baseRadius, cy + baseRadius)
                    ),
                    style = Stroke(width = (2.4f + audioLevel * 1.2f).dp.toPx())
                )

                val eyeSpacing = baseRadius * 0.31f
                val bounceY = -audioLevel * baseRadius * 0.14f - idleBreath * baseRadius * 0.15f

                // Tiny rosy cheek blush dots (brighten adorably as you speak!)
                val blushAlpha = 0.22f + audioLevel * 0.52f
                drawCircle(
                    color = blushPink.copy(alpha = blushAlpha),
                    radius = baseRadius * (0.14f + audioLevel * 0.05f),
                    center = Offset(cx - eyeSpacing * 1.38f, cy + baseRadius * 0.22f + bounceY * 0.5f)
                )
                drawCircle(
                    color = blushPink.copy(alpha = blushAlpha),
                    radius = baseRadius * (0.14f + audioLevel * 0.05f),
                    center = Offset(cx + eyeSpacing * 1.38f, cy + baseRadius * 0.22f + bounceY * 0.5f)
                )

                if (isBlinking) {
                    // Cute closed happy blink arcs
                    val arcW = baseRadius * 0.24f
                    val arcH = baseRadius * 0.14f
                    for (side in listOf(-1f, 1f)) {
                        drawArc(
                            color = Color.White,
                            startAngle = 200f,
                            sweepAngle = 140f,
                            useCenter = false,
                            topLeft = Offset(cx + side * eyeSpacing - arcW / 2f, cy - arcH / 2f + bounceY),
                            size = Size(arcW, arcH),
                            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                } else {
                    // Expressive pill eyes that perk up playfully with voice!
                    val eyeW = baseRadius * 0.19f
                    val eyeH = baseRadius * (0.29f + audioLevel * 0.10f)
                    for (side in listOf(-1f, 1f)) {
                        val ex = cx + side * eyeSpacing
                        val ey = cy - baseRadius * 0.02f + bounceY
                        drawRoundRect(
                            color = Color.White,
                            topLeft = Offset(ex - eyeW / 2f, ey - eyeH / 2f),
                            size = Size(eyeW, eyeH),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(eyeW, eyeW)
                        )
                        // Cute sparkling catchlight dot
                        drawCircle(
                            color = accent,
                            radius = eyeW * 0.28f,
                            center = Offset(ex + eyeW * 0.14f, ey - eyeH * 0.20f)
                        )
                    }
                }
            }

            // =====================================================================
            // STATE C: DONE (Happy ^ ^ smile) OR IDLE / OFF (Calm sleeping ◡ ◡)
            // =====================================================================
            else -> {
                drawCircle(
                    color = Color(0xDC0D0E14),
                    radius = baseRadius * 0.96f,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    color = if (isHappyDone) accent.copy(alpha = 0.85f) else Color(0x45FFFFFF),
                    radius = baseRadius * 0.96f,
                    center = Offset(cx, cy),
                    style = Stroke(width = if (isHappyDone) 2.2.dp.toPx() else 1.25.dp.toPx())
                )

                val eyeSpacing = baseRadius * 0.30f
                val arcW = baseRadius * 0.25f
                val arcH = baseRadius * 0.18f

                if (isHappyDone) {
                    // Happy smiling ^ ^ eyes + rosy cheeks!
                    drawCircle(
                        color = blushPink.copy(alpha = 0.45f),
                        radius = baseRadius * 0.13f,
                        center = Offset(cx - eyeSpacing * 1.35f, cy + baseRadius * 0.22f)
                    )
                    drawCircle(
                        color = blushPink.copy(alpha = 0.45f),
                        radius = baseRadius * 0.13f,
                        center = Offset(cx + eyeSpacing * 1.35f, cy + baseRadius * 0.22f)
                    )
                    for (side in listOf(-1f, 1f)) {
                        drawArc(
                            color = Color.White,
                            startAngle = 200f,
                            sweepAngle = 140f,
                            useCenter = false,
                            topLeft = Offset(cx + side * eyeSpacing - arcW / 2f, cy - arcH * 0.55f),
                            size = Size(arcW, arcH),
                            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                } else if (phase == AgentPhase.ERROR) {
                    // Cute subtle surprised > < eyes in soft rose
                    for (side in listOf(-1f, 1f)) {
                        val ex = cx + side * eyeSpacing
                        errorPath.reset()
                        errorPath.moveTo(ex - side * 4.dp.toPx(), cy - 3.dp.toPx())
                        errorPath.lineTo(ex + side * 2.dp.toPx(), cy)
                        errorPath.lineTo(ex - side * 4.dp.toPx(), cy + 3.dp.toPx())
                        drawPath(
                            path = errorPath,
                            color = SkydiveColors.Rose,
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                } else {
                    // Calm, completely still sleeping eyes (◡  ◡) when mic is OFF
                    for (side in listOf(-1f, 1f)) {
                        drawArc(
                            color = accent.copy(alpha = 0.78f),
                            startAngle = 20f,
                            sweepAngle = 140f,
                            useCenter = false,
                            topLeft = Offset(cx + side * eyeSpacing - arcW / 2f, cy - arcH * 0.35f),
                            size = Size(arcW, arcH),
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniChip(
    label: String,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = 0.18f))
            .border(1.dp, tint.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            color = tint,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun MiniModeToggle(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) Color(0xFF282834) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) SkydiveColors.Sky else Color(0xFF71717A),
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = label,
            color = if (selected) Color.White else Color(0xFFA1A1AA),
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}
