package com.skydive.fold.ui.components

import android.graphics.PathMeasure
import android.graphics.RectF
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.R
import com.skydive.fold.core.live.LiveConnectionStatus
import com.skydive.fold.core.perception.SkyInkController
import com.skydive.fold.core.perception.SkyInkSession
import com.skydive.fold.core.routing.AgentPhase
import com.skydive.fold.ui.theme.SkydiveColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

enum class SkyMood(
    @DrawableRes val drawableRes: Int,
    val badgeText: String,
    val greetingBubble: String
) {
    IDLE(
        drawableRes = R.drawable.sky_mascot_idle,
        badgeText = "Santai",
        greetingBubble = "Hai! Ketuk aku atau panggil \"Sky\" kapan saja ✨"
    ),
    LISTENING(
        drawableRes = R.drawable.sky_mascot_listening,
        badgeText = "Mendengar",
        greetingBubble = "Aku sedang mendengarkanmu dengan saksama~"
    ),
    THINKING(
        drawableRes = R.drawable.sky_mascot_thinking,
        badgeText = "Berpikir",
        greetingBubble = "Hmm, sebentar aku lihat layarmu dulu..."
    ),
    WORKING(
        drawableRes = R.drawable.sky_mascot_working,
        badgeText = "Bekerja",
        greetingBubble = "Fokus mengerjakan perintahmu! :p"
    ),
    DONE(
        drawableRes = R.drawable.sky_mascot_done,
        badgeText = "Senang",
        greetingBubble = "Yeay! Senang bisa membantumu hari ini! ^▽^"
    );

    companion object {
        fun resolve(
            phase: AgentPhase,
            liveStatus: LiveConnectionStatus,
            handsFreeOn: Boolean,
            isDrawingInk: Boolean = false
        ): SkyMood = when {
            isDrawingInk -> WORKING
            liveStatus == LiveConnectionStatus.ACTING || phase == AgentPhase.ACTING -> WORKING
            liveStatus == LiveConnectionStatus.CONNECTING || phase == AgentPhase.THINKING -> THINKING
            phase == AgentPhase.DONE -> DONE
            liveStatus == LiveConnectionStatus.SPEAKING -> DONE
            liveStatus == LiveConnectionStatus.LISTENING || handsFreeOn || phase == AgentPhase.LISTENING -> LISTENING
            else -> IDLE
        }
    }
}

/**
 * Cute 3D wool-felt Sky character avatar used inside the 64dp Floating Orb AND the Pip-style Pill Strip.
 * Features zero-jank GPU aura rings + voice-reactive bounce + automatic mood expressions!
 */
@Composable
fun SkyMascotOrbAvatar(
    mood: SkyMood,
    isActiveOrListening: Boolean,
    isSpinningWork: Boolean,
    isError: Boolean = false,
    audioLevelProvider: () -> Float = { 0f },
    size: Dp = 56.dp,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "skyOrbMotion")
    val spinDeg by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1350, easing = LinearEasing), RepeatMode.Restart),
        label = "orbSpin"
    )
    val breathPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "orbBreath"
    )

    val ringColor = when {
        isError -> SkydiveColors.Rose
        mood == SkyMood.DONE -> SkydiveColors.Emerald
        mood == SkyMood.WORKING || mood == SkyMood.THINKING -> SkydiveColors.DarkAccent
        isActiveOrListening -> SkydiveColors.Sky
        else -> Color(0x55C6B9FF)
    }

    val audio = audioLevelProvider().coerceIn(0f, 1f)
    val floatY = if (isActiveOrListening || isSpinningWork) (sin(breathPhase) * 2.2f) else 0f
    val dynamicScale = 1f + (audio * 0.11f) + if (isActiveOrListening) (sin(breathPhase) * 0.025f) else 0f

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(size)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            val r = this.size.minDimension * 0.44f

            // Soft dreamy pastel aura
            if (isActiveOrListening || isSpinningWork || mood == SkyMood.DONE) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ringColor.copy(alpha = 0.42f + audio * 0.25f),
                            Color(0xFFA78BFA).copy(alpha = 0.18f),
                            Color.Transparent
                        ),
                        center = Offset(cx, cy),
                        radius = r * (1.26f + audio * 0.22f)
                    ),
                    radius = r * (1.26f + audio * 0.22f),
                    center = Offset(cx, cy)
                )
            }

            // Cozy velvet Pip-Night cushion behind fluffy Sky so she stands out on both white & dark apps
            drawCircle(
                color = Color(0xF0222136),
                radius = r * 0.94f,
                center = Offset(cx, cy)
            )

            if (isSpinningWork) {
                rotate(degrees = spinDeg, pivot = Offset(cx, cy)) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            0.0f to Color.Transparent,
                            0.35f to SkydiveColors.Sky.copy(alpha = 0.6f),
                            0.75f to SkydiveColors.DarkAccent,
                            1.0f to Color(0xFFFFE4E6),
                            center = Offset(cx, cy)
                        ),
                        startAngle = 0f,
                        sweepAngle = 290f,
                        useCenter = false,
                        topLeft = Offset(cx - r * 0.96f, cy - r * 0.96f),
                        size = Size(r * 1.92f, r * 1.92f),
                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            } else {
                drawCircle(
                    color = ringColor.copy(alpha = if (isActiveOrListening) 0.9f else 0.45f),
                    radius = r * 0.94f,
                    center = Offset(cx, cy),
                    style = Stroke(width = if (isActiveOrListening) 2.2.dp.toPx() else 1.3.dp.toPx())
                )
            }
        }

        Image(
            painter = painterResource(id = mood.drawableRes),
            contentDescription = "Sky (${mood.badgeText})",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(size * 0.80f)
                .offset { IntOffset(0, floatY.roundToInt()) }
                .scale(dynamicScale)
        )
    }
}

/**
 * Pip-inspired interactive Storybook Hero Portrait for `HomeScreen`:
 * Fluffy 3D Sky sits on soft pastel wool-felt meadow hills beneath cotton-candy clouds,
 * gently breathing and reacting to your tap with a joyful `^ ▽ ^` giggle bounce!
 */
@Composable
fun SkyStorybookPortraitCard(
    mood: SkyMood,
    statusTitle: String,
    brainLabel: String,
    onTapSky: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var tickledHappy by remember { mutableStateOf(false) }
    val jumpOffset = remember { Animatable(0f) }

    val infinite = rememberInfiniteTransition(label = "skyPortraitBreath")
    val breathBob by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(3400, easing = LinearEasing), RepeatMode.Restart),
        label = "portraitBob"
    )

    val displayedMood = if (tickledHappy) SkyMood.DONE else mood
    val bgBottom = MaterialTheme.colorScheme.surface

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(232.dp)
            .clip(RoundedCornerShape(28.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f), RoundedCornerShape(28.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                tickledHappy = true
                onTapSky?.invoke()
                scope.launch {
                    jumpOffset.animateTo(-14f, tween(130, easing = FastOutSlowInEasing))
                    jumpOffset.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium))
                    delay(1400L)
                    tickledHappy = false
                }
            }
    ) {
        // 1. Dreamy 3D wool-felt pastel sky & hills backdrop
        Image(
            painter = painterResource(id = R.drawable.sky_mascot_hills),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        // 2. Soft storybook bottom blend into card surface + top sky mist
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color(0x1A222136),
                        0.58f to Color.Transparent,
                        0.92f to bgBottom.copy(alpha = 0.72f),
                        1.0f to bgBottom
                    )
                )
        )

        // 3. Top-left & top-right cozy pill badges (Mood + Active Brain)
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xD9222136))
                    .border(1.dp, Color(0x40C6B9FF), RoundedCornerShape(999.dp))
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            ) {
                Text(
                    text = "☁️ Sky · ${displayedMood.badgeText}",
                    color = Color(0xFFFFFDF9),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xCC222136))
                    .border(1.dp, Color(0x36FFFFFF), RoundedCornerShape(999.dp))
                    .padding(horizontal = 11.dp, vertical = 5.dp)
            ) {
                Text(
                    text = brainLabel,
                    color = Color(0xFFC6B9FF),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }

        // 4. Soft plum ground shadow on the meadow hill beneath Sky's paws
        Canvas(
            modifier = Modifier
                .size(width = 136.dp, height = 28.dp)
                .align(Alignment.BottomCenter)
                .offset(y = (-34).dp)
        ) {
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x48382346), Color.Transparent),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = size.width * 0.5f
                ),
                size = size
            )
        }

        // 5. Adorable 3D Fluffy Sky sitting on the meadow hill, gently breathing!
        val gentleY = sin(breathBob) * 3.5f + jumpOffset.value
        Image(
            painter = painterResource(id = displayedMood.drawableRes),
            contentDescription = "Karakter Sky",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(152.dp)
                .align(Alignment.BottomCenter)
                .offset { IntOffset(0, (-28.dp.toPx() + gentleY.dp.toPx()).roundToInt()) }
        )

        // 6. Cozy speech/greeting bubble anchored cleanly at the bottom
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xE6222136))
                .border(1.dp, Color(0x42C6B9FF), RoundedCornerShape(999.dp))
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text(
                text = if (tickledHappy) "Hehe, halo! Aku siap bantu apa aja~ ^▽^"
                else statusTitle.ifBlank { displayedMood.greetingBubble },
                color = Color(0xFFFFFDF9),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Freedive-inspired Floating Cream Sketchpad Paper (`SkyFloatingSketchpadCard`):
 * Animates live or completed multi-color vector ink strokes with a cute golden pen dot
 * and lets the user save a crisp 2048x2048 PNG straight to Gallery (`Pictures/Skydive`).
 */
@Composable
fun SkyFloatingSketchpadCard(
    session: SkyInkSession,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    var saveFeedback by remember(session.id) { mutableStateOf("") }

    // Smooth progressive stroke reveal animation
    val revealProgress = remember(session.id) { Animatable(0f) }
    val strokeCount = session.strokes.size
    LaunchedEffect(strokeCount, session.isStreaming) {
        if (strokeCount > 0) {
            revealProgress.animateTo(
                targetValue = strokeCount.toFloat(),
                animationSpec = tween(
                    durationMillis = ((strokeCount - revealProgress.value).coerceAtLeast(0.5f) * 190f)
                        .roundToInt()
                        .coerceIn(180, 2600),
                    easing = FastOutSlowInEasing
                )
            )
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.widthIn(max = 310.dp)
    ) {
        // Warm storybook cream paper canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFFFFFEFA), Color(0xFFFFF5EB))
                    )
                )
                .border(1.5.dp, Color(0x38A85B36), RoundedCornerShape(24.dp))
        ) {
            val nativePaint = remember {
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.STROKE
                    strokeCap = android.graphics.Paint.Cap.ROUND
                    strokeJoin = android.graphics.Paint.Join.ROUND
                }
            }
            val partialPath = remember { android.graphics.Path() }
            val pathMeasure = remember { PathMeasure() }
            val tipPos = remember { FloatArray(2) }

            Canvas(modifier = Modifier.fillMaxSize()) {
                val inset = size.minDimension * 0.075f
                val page = RectF(inset, inset, size.width - inset, size.height - inset)
                val unitWidth = page.width() / 155f
                val currentReveal = revealProgress.value
                val fullCount = currentReveal.toInt().coerceAtMost(session.strokes.size)
                val activeFrac = (currentReveal - fullCount).coerceIn(0f, 1f)

                drawIntoCanvas { canvas ->
                    for (i in 0 until fullCount) {
                        val s = session.strokes[i]
                        nativePaint.color = s.argbColor
                        nativePaint.strokeWidth = (s.widthUnits * unitWidth).coerceAtLeast(2.5f)
                        canvas.nativeCanvas.drawPath(s.buildFullAndroidPath(page), nativePaint)
                    }
                    if (fullCount < session.strokes.size && activeFrac > 0.01f) {
                        val active = session.strokes[fullCount]
                        nativePaint.color = active.argbColor
                        nativePaint.strokeWidth = (active.widthUnits * unitWidth).coerceAtLeast(2.5f)
                        val full = active.buildFullAndroidPath(page)
                        pathMeasure.setPath(full, false)
                        val stopDist = pathMeasure.length * activeFrac
                        partialPath.reset()
                        pathMeasure.getSegment(0f, stopDist, partialPath, true)
                        canvas.nativeCanvas.drawPath(partialPath, nativePaint)
                        if (pathMeasure.getPosTan(stopDist, tipPos, null)) {
                            // Cute glowing pen nib at the live drawing tip!
                            drawCircle(
                                color = Color(0xFF6350CC).copy(alpha = 0.28f),
                                radius = 12.dp.toPx(),
                                center = Offset(tipPos[0], tipPos[1])
                            )
                            drawCircle(
                                color = Color(0xFF222136),
                                radius = 5.dp.toPx(),
                                center = Offset(tipPos[0], tipPos[1])
                            )
                        }
                    }
                }
            }
        }

        // Cozy Pip-Night action bar underneath the sketchpad ("Simpan PNG" + "Tutup")
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(SkydiveColors.PillBackground)
                .border(1.dp, SkydiveColors.PillBorder, RoundedCornerShape(20.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Text(
                text = saveFeedback.ifBlank {
                    if (session.isStreaming) "Sky sedang menggambar (${session.strokes.size})..."
                    else "${session.strokes.size} goresan selesai ✨"
                },
                color = Color(0xFFFFFDF9),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!session.isStreaming && session.strokes.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(SkydiveColors.PipIrisButton)
                        .clickable {
                            val ok = SkyInkController.saveCurrentToGallery(ctx)
                            saveFeedback = if (ok) "Tersimpan di Galeri! ✨" else "Gagal menyimpan"
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Simpan",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(SkydiveColors.PillSurface)
                    .clickable { SkyInkController.dismiss() }
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "Tutup",
                    color = Color(0xFFD0CEE2),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}
