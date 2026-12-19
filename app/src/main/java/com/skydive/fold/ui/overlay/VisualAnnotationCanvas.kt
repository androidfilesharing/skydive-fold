package com.skydive.fold.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.routing.AgentPhase
import com.skydive.fold.ui.theme.SkydiveColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full-screen non-touchable 120Hz GPU visual overlay:
 * - Action / Live Mode: Silky curved-arc Living Sky Mascot Cursor (ZERO harsh lines, ZERO clunky boxes!)
 *   that remembers its position across steps, banks gently into curves with Apple-smooth quintic easing,
 *   floats softly while pausing, and performs an organic squishy press + soft ripple on tap.
 * - Guidance Mode: glowing amber highlight box + clean pointer arrow + floating tooltip.
 */
@Composable
fun VisualAnnotationOverlay() {
    val annotationState by remember {
        SkydiveApp.instance.orchestrator.uiState
            .map { it.visualAnnotation }
            .distinctUntilChanged()
    }.collectAsState(initial = SkydiveApp.instance.orchestrator.uiState.value.visualAnnotation)
    val annotation = annotationState

    val phase by remember {
        SkydiveApp.instance.orchestrator.uiState
            .map { it.phase }
            .distinctUntilChanged()
    }.collectAsState(initial = SkydiveApp.instance.orchestrator.uiState.value.phase)

    val liveActive by remember {
        SkydiveApp.instance.liveEngine.state
            .map { it.isActive }
            .distinctUntilChanged()
    }.collectAsState(initial = SkydiveApp.instance.liveEngine.state.value.isActive)

    val enableGlidingCursor by remember {
        SkydiveApp.instance.configStore.config
            .map { it.enableGlidingCursor }
            .distinctUntilChanged()
    }.collectAsState(initial = SkydiveApp.instance.configStore.config.value.enableGlidingCursor)

    val sessionActive = liveActive ||
        phase == AgentPhase.THINKING ||
        phase == AgentPhase.ACTING

    // Persistent normalized mascot state (kept alive across consecutive taps so it NEVER teleports!)
    var startPt by remember { mutableStateOf(Offset(0.86f, 0.12f)) }
    var ctrlPt by remember { mutableStateOf(Offset(0.86f, 0.12f)) }
    var endPt by remember { mutableStateOf(Offset(0.86f, 0.12f)) }
    var secondaryStartPt by remember { mutableStateOf<Offset?>(null) }
    var secondaryEndPt by remember { mutableStateOf<Offset?>(null) }
    var curX by remember { mutableFloatStateOf(0.86f) }
    var curY by remember { mutableFloatStateOf(0.12f) }
    var gazeDir by remember { mutableStateOf(Offset(0f, 0f)) }

    val flightT = remember { Animatable(1f) }
    val cursorAlpha = remember { Animatable(if (annotation != null) 1f else 0f) }
    val pressScale = remember { Animatable(1f) }
    val tiltDeg = remember { Animatable(0f) }
    val rippleProgress = remember { Animatable(1f) }

    // Smoothly fade cursor out only after activity finishes
    LaunchedEffect(annotation, sessionActive) {
        if (annotation == null) {
            if (!sessionActive) {
                cursorAlpha.animateTo(0f, tween(280, easing = FastOutSlowInEasing))
                curX = 0.86f
                curY = 0.12f
                endPt = Offset(0.86f, 0.12f)
            } else {
                delay(1800L)
                cursorAlpha.animateTo(0f, tween(340, easing = FastOutSlowInEasing))
            }
        }
    }

    LaunchedEffect(annotation?.createdAtMs) {
        val ann = annotation ?: return@LaunchedEffect
        val target = ann.tapPointNorm
        val secStart = ann.secondaryStartNorm
        val secEnd = ann.secondaryEndNorm

        // True Dual-Cursor Pinch-to-Zoom Animation (2 Sky cursors gliding simultaneously!)
        if (target != null && ann.swipeEndNorm != null && secStart != null && secEnd != null && !ann.isGuidance && enableGlidingCursor) {
            val sx1 = (target.first / 1000f).coerceIn(0.04f, 0.96f)
            val sy1 = (target.second / 1000f).coerceIn(0.04f, 0.96f)
            val ex1 = (ann.swipeEndNorm.first / 1000f).coerceIn(0.04f, 0.96f)
            val ey1 = (ann.swipeEndNorm.second / 1000f).coerceIn(0.04f, 0.96f)
            val sx2 = (secStart.first / 1000f).coerceIn(0.04f, 0.96f)
            val sy2 = (secStart.second / 1000f).coerceIn(0.04f, 0.96f)
            val ex2 = (secEnd.first / 1000f).coerceIn(0.04f, 0.96f)
            val ey2 = (secEnd.second / 1000f).coerceIn(0.04f, 0.96f)

            startPt = Offset(sx1, sy1)
            ctrlPt = Offset((sx1 + ex1) * 0.5f, (sy1 + ey1) * 0.5f)
            endPt = Offset(ex1, ey1)
            secondaryStartPt = Offset(sx2, sy2)
            secondaryEndPt = Offset(ex2, ey2)
            gazeDir = Offset((ex1 - sx1).coerceIn(-1f, 1f), (ey1 - sy1).coerceIn(-1f, 1f))

            flightT.snapTo(0f)
            cursorAlpha.snapTo(1f)
            try {
                launch {
                    rippleProgress.snapTo(0f)
                    rippleProgress.animateTo(1f, tween(420, easing = FastOutSlowInEasing))
                }
                flightT.animateTo(1f, tween(420, easing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)))
                curX = ex1
                curY = ey1
                delay(220L)
            } finally {
                // Guarantee Finger #2 clears cleanly even if cancelled mid-pinch!
                secondaryStartPt = null
                secondaryEndPt = null
            }
            return@LaunchedEffect
        }

        secondaryStartPt = null
        secondaryEndPt = null
        val isBatchFinished = ann.multiTargetsNorm.size >= 2 && ann.multiActiveIndex >= ann.multiTargetsNorm.size
        if (isBatchFinished) {
            // Completion celebration frame: keep emerald halos visible cleanly without re-gliding or double-rippling!
            rippleProgress.snapTo(1f)
            cursorAlpha.snapTo(1f)
            return@LaunchedEffect
        }
        if (target != null && !ann.isGuidance && enableGlidingCursor) {
            val tx = (target.first / 1000f).coerceIn(0.03f, 0.94f)
            val ty = (target.second / 1000f).coerceIn(0.03f, 0.94f)
            val sx = curX
            val sy = curY
            val dx = tx - sx
            val dy = ty - sy
            val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(0.001f)

            // Gentle organic curved Bézier arc (perpendicular bow ~10% of distance, never robotic straight rails!)
            val midX = (sx + tx) * 0.5f
            val midY = (sy + ty) * 0.5f
            val arcAmp = (dist * 0.14f).coerceIn(0.015f, 0.085f)
            val perpX = -dy / dist
            val perpY = dx / dist
            startPt = Offset(sx, sy)
            ctrlPt = Offset(
                (midX + perpX * arcAmp).coerceIn(0.02f, 0.96f),
                (midY + perpY * arcAmp).coerceIn(0.02f, 0.96f)
            )
            endPt = Offset(tx, ty)
            gazeDir = Offset((dx / dist).coerceIn(-1f, 1f), (dy / dist).coerceIn(-1f, 1f))

            val isBatchStep = ann.multiTargetsNorm.size >= 2
            val glideMs = if (isBatchStep) {
                (110 + (dist * 120f).roundToInt()).coerceIn(110, 190)
            } else {
                (200 + (dist * 220f).roundToInt()).coerceIn(200, 380)
            }
            val bankAngle = (dx * 22f).coerceIn(-11f, 11f)

            rippleProgress.snapTo(1f)
            flightT.snapTo(0f)
            cursorAlpha.snapTo(1f)

            val tiltJob = launch {
                tiltDeg.animateTo(bankAngle, tween(glideMs / 2, easing = FastOutSlowInEasing))
                tiltDeg.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessLow))
            }

            try {
                // Silky Apple-style quintic ease-out glide along the quadratic Bézier curve
                flightT.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = glideMs,
                        easing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
                    )
                )
                curX = tx
                curY = ty

                // Handle swipe glide smoothly without any line
                val swipeEnd = ann.swipeEndNorm
                if (swipeEnd != null) {
                    val ex = (swipeEnd.first / 1000f).coerceIn(0.05f, 0.94f)
                    val ey = (swipeEnd.second / 1000f).coerceIn(0.05f, 0.94f)
                    startPt = Offset(tx, ty)
                    ctrlPt = Offset((tx + ex) * 0.5f, (ty + ey) * 0.5f)
                    endPt = Offset(ex, ey)
                    flightT.snapTo(0f)
                    launch {
                        rippleProgress.snapTo(0f)
                        rippleProgress.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
                    }
                    flightT.animateTo(1f, tween(310, easing = CubicBezierEasing(0.25f, 0.9f, 0.35f, 1.0f)))
                    curX = ex
                    curY = ey
                } else {
                    // Soft, bouncy organic press + clean ripple ring
                    launch {
                        rippleProgress.snapTo(0f)
                        rippleProgress.animateTo(1f, tween(420, easing = FastOutSlowInEasing))
                    }
                    pressScale.animateTo(0.84f, tween(75, easing = FastOutSlowInEasing))
                    pressScale.animateTo(1.0f, spring(dampingRatio = 0.52f, stiffness = Spring.StiffnessMedium))
                }
            } finally {
                // Capture exact mid-flight Bézier coordinates if interrupted by rapid Multi-Cursor step -> 0 teleport!
                val tNow = flightT.value.coerceIn(0f, 1f)
                val invNow = 1f - tNow
                curX = ((invNow * invNow * startPt.x) + (2f * invNow * tNow * ctrlPt.x) + (tNow * tNow * endPt.x)).coerceIn(0.03f, 0.94f)
                curY = ((invNow * invNow * startPt.y) + (2f * invNow * tNow * ctrlPt.y) + (tNow * tNow * endPt.y)).coerceIn(0.03f, 0.94f)
                tiltJob.cancel()
            }
            tiltDeg.animateTo(0f, tween(120))
        } else if (target != null) {
            rippleProgress.snapTo(0f)
            rippleProgress.animateTo(1f, tween(360, easing = FastOutSlowInEasing))
        }
    }

    // Don't even compose Canvas when completely invisible and no guidance active
    val isActiveAnnotation = annotation != null
    if (!isActiveAnnotation && cursorAlpha.value <= 0.01f) return

    // Gentle living float bob ONLY while an active non-guidance annotation is visible;
    // keep State reference (never read .value in composition) so Canvas reads in draw phase -> 0 recompositions!
    val bobPhaseState: State<Float> = if (isActiveAnnotation && annotation?.isGuidance != true && enableGlidingCursor) {
        val inf = rememberInfiniteTransition(label = "skyCursorHover")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
            label = "bob"
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

    // Reusable native Paths so 120Hz draw passes allocate ZERO Skia Path objects per frame!
    val mascotBodyPath = remember {
        Path().apply {
            moveTo(2f, 2f)
            cubicTo(22f, 4f, 52f, 18f, 60f, 32f)
            cubicTo(65f, 43f, 54f, 60f, 39f, 58f)
            cubicTo(24f, 56f, 11f, 43f, 6f, 26f)
            cubicTo(2f, 15f, 0f, 6f, 2f, 2f)
            close()
        }
    }
    val guidanceArrowPath = remember { Path() }
    val badgeTextPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textAlign = android.graphics.Paint.Align.CENTER
            textSize = 23f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        // Scale cursor proportionally to display DPI so it stays vivid & legible on 8.0" 420dpi Z Fold 7 (~36dp)!
        val dpiScale = (density.density / 1.75f).coerceIn(1.12f, 1.85f)
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }

        Canvas(modifier = Modifier.fillMaxSize()) {
            // 1. Guidance Mode ONLY: Highlight box + pointer arrow
            if (annotation != null && annotation.isGuidance) {
                val accentColor = SkydiveColors.Amber
                annotation.boundsNorm?.let { b ->
                    val left = (b.left / 1000f) * size.width
                    val top = (b.top / 1000f) * size.height
                    val w = ((b.right - b.left) / 1000f) * size.width
                    val h = ((b.bottom - b.top) / 1000f) * size.height

                    drawRoundRect(
                        color = accentColor.copy(alpha = 0.14f),
                        topLeft = Offset(left, top),
                        size = Size(w.coerceAtLeast(16f), h.coerceAtLeast(16f)),
                        cornerRadius = CornerRadius(18f, 18f)
                    )
                    drawRoundRect(
                        color = accentColor.copy(alpha = 0.92f),
                        topLeft = Offset(left, top),
                        size = Size(w.coerceAtLeast(16f), h.coerceAtLeast(16f)),
                        cornerRadius = CornerRadius(18f, 18f),
                        style = Stroke(width = 4.5f)
                    )

                    val targetX = left + w / 2f
                    val pointFromAbove = top > size.height * 0.22f
                    val tipY = if (pointFromAbove) top - 12f else top + h + 12f
                    val tailY = if (pointFromAbove) tipY - 64f else tipY + 64f

                    drawLine(
                        color = accentColor,
                        start = Offset(targetX, tailY),
                        end = Offset(targetX, tipY),
                        strokeWidth = 6f,
                        cap = StrokeCap.Round
                    )
                    guidanceArrowPath.reset()
                    val dir = if (pointFromAbove) -1f else 1f
                    guidanceArrowPath.moveTo(targetX - 15f, tipY + 18f * dir)
                    guidanceArrowPath.lineTo(targetX, tipY)
                    guidanceArrowPath.lineTo(targetX + 15f, tipY + 18f * dir)
                    drawPath(
                        path = guidanceArrowPath,
                        color = accentColor,
                        style = Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }

            // 2. Action / Live Mode: Pure silky curved-arc Living Sky Mascot Cursor (single, dual pinch, or multi-cursor batch!)
            if (annotation?.isGuidance != true) {
                val alpha = cursorAlpha.value
                if (enableGlidingCursor && alpha > 0.01f) {
                    val t = flightT.value
                    val inv = 1f - t
                    val floatBobPx = sin(bobPhaseState.value) * 3.5f

                    val s2Start = secondaryStartPt
                    val s2End = secondaryEndPt
                    val isDualPinch = s2Start != null && s2End != null

                    // Render coordinated multi-color companion cursors & completion rings during ActionBatch!
                    val multiPts = annotation?.multiTargetsNorm.orEmpty()
                    val activeIdx = annotation?.multiActiveIndex ?: 0
                    val isMultiBatch = multiPts.size >= 2
                    if (isMultiBatch) {
                        multiPts.forEachIndexed { idx, pt ->
                            val px = (pt.first / 1000f) * size.width
                            val py = (pt.second / 1000f) * size.height
                            val style = SkyCursorPalette.styleForIndex(idx)
                            if (idx < activeIdx) {
                                // Completed step: distinct colored halo + bright emerald check core
                                drawCircle(
                                    color = style.rimStart.copy(alpha = 0.22f * alpha),
                                    radius = 24f,
                                    center = Offset(px, py)
                                )
                                drawCircle(
                                    color = style.rimEnd.copy(alpha = 0.85f * alpha),
                                    radius = 20f,
                                    center = Offset(px, py),
                                    style = Stroke(width = 3.6f)
                                )
                                drawCircle(
                                    color = SkydiveColors.Emerald.copy(alpha = 0.92f * alpha),
                                    radius = 7f,
                                    center = Offset(px, py)
                                )
                            } else if (idx > activeIdx) {
                                // Queued companion Sky cursor with its OWN vivid color + crisp number badge!
                                drawCircle(
                                    color = style.rimStart.copy(alpha = 0.20f * alpha),
                                    radius = 26f,
                                    center = Offset(px, py)
                                )
                                drawCircle(
                                    color = style.rimEnd.copy(alpha = 0.82f * alpha),
                                    radius = 26f,
                                    center = Offset(px, py),
                                    style = Stroke(width = 3.0f)
                                )
                                drawSkyMascotCursor(
                                    bodyPath = mascotBodyPath,
                                    tip = Offset(px, py + floatBobPx * 0.7f),
                                    scale = 0.86f * dpiScale,
                                    rotationDeg = 0f,
                                    gaze = Offset.Zero,
                                    alpha = 0.94f * alpha,
                                    style = style,
                                    badgeNumber = idx + 1,
                                    badgeTextPaint = badgeTextPaint
                                )
                            }
                        }
                    }

                    val isBatchDoneState = isMultiBatch && activeIdx >= multiPts.size
                    // Quadratic Bézier evaluation: B(t) = (1-t)^2 P0 + 2(1-t)t P1 + t^2 P2
                    val bx = (inv * inv * startPt.x) + (2f * inv * t * ctrlPt.x) + (t * t * endPt.x)
                    val by = (inv * inv * startPt.y) + (2f * inv * t * ctrlPt.y) + (t * t * endPt.y)
                    val maxTipX = (size.width - 78f * dpiScale).coerceAtLeast(16f)
                    val maxTipY = (size.height - 68f * dpiScale).coerceAtLeast(16f)
                    val tipPx = Offset(
                        (bx * size.width).coerceIn(8f, maxTipX),
                        (by * size.height + floatBobPx).coerceIn(18f, maxTipY)
                    )

                    val primaryStyle = when {
                        isMultiBatch -> SkyCursorPalette.styleForIndex(activeIdx.coerceAtMost(multiPts.lastIndex))
                        else -> SkyCursorPalette.styleForIndex(0)
                    }
                    val primaryBadge = when {
                        isDualPinch -> 1
                        isMultiBatch -> activeIdx.coerceAtMost(multiPts.lastIndex) + 1
                        else -> null
                    }

                    // Vivid dual ripple ring matching the active cursor's color (skipped on emerald completion state!)
                    val rp = rippleProgress.value
                    if (!isBatchDoneState && rp in 0.01f..0.98f) {
                        val contactPx = Offset(endPt.x * size.width, endPt.y * size.height)
                        drawCircle(
                            color = primaryStyle.rimStart.copy(alpha = (1f - rp) * 0.62f * alpha),
                            radius = 12f + (rp * 54f),
                            center = contactPx,
                            style = Stroke(width = 4.2f)
                        )
                        drawCircle(
                            color = primaryStyle.rimEnd.copy(alpha = (1f - rp) * 0.36f * alpha),
                            radius = 8f + (rp * 34f),
                            center = contactPx,
                            style = Stroke(width = 2.6f)
                        )
                    }

                    if (!isBatchDoneState) {
                        drawSkyMascotCursor(
                            bodyPath = mascotBodyPath,
                            tip = tipPx,
                            scale = pressScale.value * dpiScale,
                            rotationDeg = tiltDeg.value,
                            gaze = gazeDir,
                            alpha = alpha,
                            style = primaryStyle,
                            badgeNumber = primaryBadge,
                            badgeTextPaint = badgeTextPaint
                        )
                    }

                    // Second simultaneous Sky cursor during true 2-finger Pinch-to-Zoom (vivid Coral Pink #2!)
                    if (isDualPinch) {
                        val secondStyle = SkyCursorPalette.styleForIndex(1)
                        val bx2 = s2Start.x + (s2End.x - s2Start.x) * t
                        val by2 = s2Start.y + (s2End.y - s2Start.y) * t
                        val tip2Px = Offset(bx2 * size.width, by2 * size.height - floatBobPx * 0.5f)
                        if (rp in 0.01f..0.98f) {
                            drawCircle(
                                color = secondStyle.rimStart.copy(alpha = (1f - rp) * 0.62f * alpha),
                                radius = 12f + (rp * 50f),
                                center = tip2Px,
                                style = Stroke(width = 4.0f)
                            )
                        }
                        drawSkyMascotCursor(
                            bodyPath = mascotBodyPath,
                            tip = tip2Px,
                            scale = 0.98f * dpiScale,
                            rotationDeg = -tiltDeg.value,
                            gaze = Offset(-gazeDir.x, -gazeDir.y),
                            alpha = alpha,
                            style = secondStyle,
                            badgeNumber = 2,
                            badgeTextPaint = badgeTextPaint
                        )
                    }
                } else if (!enableGlidingCursor && annotation?.tapPointNorm != null) {
                    val rp = rippleProgress.value
                    val cx = (annotation.tapPointNorm.first / 1000f) * size.width
                    val cy = (annotation.tapPointNorm.second / 1000f) * size.height
                    drawCircle(
                        color = SkydiveColors.Sky.copy(alpha = (1f - rp) * 0.45f),
                        radius = 18f + (rp * 50f),
                        center = Offset(cx, cy),
                        style = Stroke(width = 3.5f)
                    )
                }
            }
        }

        // 3. Guidance Mode Tooltip ONLY (Action Mode stays ultra-clean — zero extra box beside cursor!)
        if (annotation != null && annotation.isGuidance && annotation.caption.isNotBlank() && annotation.boundsNorm != null) {
            val b = annotation.boundsNorm
            val targetX = ((b.centerX / 1000f) * widthPx).roundToInt()
            val above = b.top > 260
            val tooltipEstW = with(density) { 260.dp.toPx() }
            val marginPx = with(density) { 12.dp.toPx() }
            val aboveOffsetPx = with(density) { 78.dp.toPx() }
            val belowOffsetPx = with(density) { 42.dp.toPx() }
            val minTopPx = with(density) { 64.dp.toPx() }
            val maxBottomMarginPx = with(density) { 96.dp.toPx() }

            val yPx = if (above) {
                (((b.top / 1000f) * heightPx) - aboveOffsetPx).coerceAtLeast(minTopPx).roundToInt()
            } else {
                (((b.bottom / 1000f) * heightPx) + belowOffsetPx).coerceAtMost((heightPx - maxBottomMarginPx).coerceAtLeast(minTopPx)).roundToInt()
            }
            val maxX = (widthPx - tooltipEstW - marginPx).coerceAtLeast(marginPx)
            val xPx = (targetX - (tooltipEstW / 2f)).coerceIn(marginPx, maxX).roundToInt()

            Box(
                modifier = Modifier
                    .offset { IntOffset(xPx, yPx) }
                    .widthIn(min = 160.dp, max = 280.dp)
                    .background(SkydiveColors.PillBackground, RoundedCornerShape(14.dp))
                    .border(1.dp, SkydiveColors.Amber.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = annotation.caption,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

/**
 * High-contrast 5-color visual identity palette for Multi-Cursor Sky Mascots so every cursor
 * (Cursor #1..#5 in ActionBatch and Finger #1/#2 in PinchZoom) pops clearly on light & dark UIs!
 */
data class SkyCursorStyle(
    val name: String,
    val bodyTop: Color,
    val bodyMid: Color,
    val bodyBottom: Color,
    val rimStart: Color,
    val rimEnd: Color,
    val glow: Color,
    val cheek: Color,
    val badgeBg: Color
)

object SkyCursorPalette {
    val styles: List<SkyCursorStyle> = listOf(
        // #1 Vibrant Sky Cyan-Blue
        SkyCursorStyle(
            name = "Cyan",
            bodyTop = Color(0xFFF0F9FF),
            bodyMid = Color(0xFFBAE6FD),
            bodyBottom = Color(0xFF7DD3FC),
            rimStart = Color(0xFF0EA5E9),
            rimEnd = Color(0xFF2563EB),
            glow = Color(0xFF38BDF8),
            cheek = Color(0xFFF472B6),
            badgeBg = Color(0xFF0284C7)
        ),
        // #2 Vivid Coral Rose-Pink (Finger #2 in PinchZoom & Target #2 in Batch)
        SkyCursorStyle(
            name = "Coral",
            bodyTop = Color(0xFFFFF1F2),
            bodyMid = Color(0xFFFECDD3),
            bodyBottom = Color(0xFFFDA4AF),
            rimStart = Color(0xFFFB7185),
            rimEnd = Color(0xFFE11D48),
            glow = Color(0xFFF43F5E),
            cheek = Color(0xFFFB923C),
            badgeBg = Color(0xFFE11D48)
        ),
        // #3 Bright Emerald Mint (Target #3 in Batch)
        SkyCursorStyle(
            name = "Emerald",
            bodyTop = Color(0xFFECFDF5),
            bodyMid = Color(0xFFA7F3D0),
            bodyBottom = Color(0xFF6EE7B7),
            rimStart = Color(0xFF10B981),
            rimEnd = Color(0xFF047857),
            glow = Color(0xFF34D399),
            cheek = Color(0xFFF472B6),
            badgeBg = Color(0xFF059669)
        ),
        // #4 Vivid Amber Sunset Gold (Target #4 in Batch)
        SkyCursorStyle(
            name = "Amber",
            bodyTop = Color(0xFFFFFBEB),
            bodyMid = Color(0xFFFDE68A),
            bodyBottom = Color(0xFFFCD34D),
            rimStart = Color(0xFFF59E0B),
            rimEnd = Color(0xFFEA580C),
            glow = Color(0xFFFBBF24),
            cheek = Color(0xFFFB7185),
            badgeBg = Color(0xFFD97706)
        ),
        // #5 Electric Violet Purple (Target #5 in Batch)
        SkyCursorStyle(
            name = "Violet",
            bodyTop = Color(0xFFF5F3FF),
            bodyMid = Color(0xFFDDD6FE),
            bodyBottom = Color(0xFFC4B5FD),
            rimStart = Color(0xFFA78BFA),
            rimEnd = Color(0xFF7C3AED),
            glow = Color(0xFF8B5CF6),
            cheek = Color(0xFFF472B6),
            badgeBg = Color(0xFF7C3AED)
        )
    )

    fun styleForIndex(index: Int): SkyCursorStyle {
        val safeIdx = ((index % styles.size) + styles.size) % styles.size
        return styles[safeIdx]
    }
}

/**
 * Draws the cute 3D-shaded rounded pointer mascot ("Sky") with distinct high-contrast coloring,
 * crisp outer halo for white & dark screens, glossy direction-tracking eyes, and optional multi-cursor badge.
 */
private fun DrawScope.drawSkyMascotCursor(
    bodyPath: Path,
    tip: Offset,
    scale: Float,
    rotationDeg: Float,
    gaze: Offset,
    alpha: Float,
    style: SkyCursorStyle = SkyCursorPalette.styleForIndex(0),
    badgeNumber: Int? = null,
    badgeTextPaint: android.graphics.Paint? = null
) {
    withTransform({
        translate(left = tip.x, top = tip.y)
        rotate(degrees = rotationDeg, pivot = Offset.Zero)
        scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
    }) {
        // Soft vivid colored aura behind mascot
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    style.glow.copy(alpha = 0.42f * alpha),
                    style.rimEnd.copy(alpha = 0.16f * alpha),
                    Color.Transparent
                ),
                center = Offset(30f, 32f),
                radius = 58f
            ),
            radius = 58f,
            center = Offset(30f, 32f)
        )

        // Crisp dark drop-shadow so cursor stays razor-visible on bright white screens too
        withTransform({ translate(left = 3f, top = 6f) }) {
            drawPath(path = bodyPath, color = Color(0xFF020617).copy(alpha = 0.34f * alpha))
        }

        // White outer contrast outline (guarantees legibility on dark wallpapers & videos)
        drawPath(
            path = bodyPath,
            color = Color.White.copy(alpha = 0.92f * alpha),
            style = Stroke(width = 7.0f, join = StrokeJoin.Round, cap = StrokeCap.Round)
        )

        // Vivid tinted 3D body fill
        drawPath(
            path = bodyPath,
            brush = Brush.linearGradient(
                colors = listOf(
                    style.bodyTop.copy(alpha = alpha),
                    style.bodyMid.copy(alpha = alpha),
                    style.bodyBottom.copy(alpha = alpha)
                ),
                start = Offset(0f, 0f),
                end = Offset(62f, 62f)
            )
        )

        // Bold colored rim
        drawPath(
            path = bodyPath,
            brush = Brush.linearGradient(
                colors = listOf(
                    style.rimStart.copy(alpha = 0.98f * alpha),
                    style.rimEnd.copy(alpha = 0.98f * alpha)
                ),
                start = Offset(0f, 0f),
                end = Offset(60f, 60f)
            ),
            style = Stroke(width = 3.8f, join = StrokeJoin.Round, cap = StrokeCap.Round)
        )

        // Glossy eyes tracking target direction + cute Pip-style kawaii smile (• ◡ •)
        val gx = gaze.x * 2.2f
        val gy = gaze.y * 2.2f
        val leftEye = Offset(25f + gx, 30f + gy)
        val rightEye = Offset(42f + gx, 34f + gy)

        drawCircle(color = Color(0xFF221C35).copy(alpha = alpha), radius = 4.6f, center = leftEye)
        drawCircle(color = Color(0xFF221C35).copy(alpha = alpha), radius = 4.6f, center = rightEye)
        drawCircle(color = Color.White.copy(alpha = alpha), radius = 1.7f, center = Offset(leftEye.x - 1.2f, leftEye.y - 1.4f))
        drawCircle(color = Color.White.copy(alpha = alpha), radius = 1.7f, center = Offset(rightEye.x - 1.2f, rightEye.y - 1.4f))

        // Cute tiny curved smile tucked sweetly between the eyes
        drawArc(
            color = Color(0xFF221C35).copy(alpha = 0.92f * alpha),
            startAngle = 22f,
            sweepAngle = 136f,
            useCenter = false,
            topLeft = Offset(29.5f + gx, 31.5f + gy),
            size = Size(8.5f, 6.2f),
            style = Stroke(width = 2.2f, cap = StrokeCap.Round)
        )

        // Rosy blush dots
        drawCircle(color = style.cheek.copy(alpha = 0.65f * alpha), radius = 3.8f, center = Offset(19.5f, 37.5f))
        drawCircle(color = style.cheek.copy(alpha = 0.65f * alpha), radius = 3.8f, center = Offset(46.5f, 42.5f))

        // Crisp numbered multi-cursor pill badge (#1..#5) when multiple cursors are active
        if (badgeNumber != null) {
            val badgeCenter = Offset(55f, 13f)
            drawCircle(
                color = Color.White.copy(alpha = 0.96f * alpha),
                radius = 14.5f,
                center = badgeCenter
            )
            drawCircle(
                color = style.badgeBg.copy(alpha = alpha),
                radius = 12f,
                center = badgeCenter
            )
            if (badgeTextPaint != null) {
                badgeTextPaint.alpha = (alpha * 255f).roundToInt().coerceIn(0, 255)
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawText(
                        badgeNumber.toString(),
                        badgeCenter.x,
                        badgeCenter.y + 8f,
                        badgeTextPaint
                    )
                }
            }
        }
    }
}
