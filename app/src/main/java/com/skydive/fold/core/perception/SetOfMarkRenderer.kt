package com.skydive.fold.core.perception

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Renders minimalist Set-of-Mark numbered badges onto a downscaled JPEG screenshot
 * and detects FLAG_SECURE black frames.
 */
object SetOfMarkRenderer {

    // Adaptive long-edge resolution (Freedive / Pip speed standard: ~960px long edge -> ~4x fewer vision tokens & 3x faster!)
    const val LIVE_STREAM_SHORT_EDGE = 720
    const val AUTONOMOUS_HD_SHORT_EDGE = 960
    const val LIVE_JPEG_QUALITY = 70
    const val AUTONOMOUS_HD_JPEG_QUALITY = 76

    /**
     * Ultra-fast 64-bit perceptual difference hash (9x8 grayscale gradient, <1ms on CPU).
     * Lets Loop Guard detect real visual changes on custom canvases (IG Story filters, TikTok,
     * Maps, Flutter/Unity games) where Accessibility UI trees are empty or static!
     */
    fun computePerceptualDHash(source: Bitmap): String {
        if (source.width < 9 || source.height < 8) return ""
        val small = Bitmap.createScaledBitmap(source, 9, 8, true)
        return try {
            var bits = 0L
            var bitIdx = 0
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    val c1 = small.getPixel(x, y)
                    val c2 = small.getPixel(x + 1, y)
                    val lum1 = (Color.red(c1) * 30 + Color.green(c1) * 59 + Color.blue(c1) * 11)
                    val lum2 = (Color.red(c2) * 30 + Color.green(c2) * 59 + Color.blue(c2) * 11)
                    if (lum1 > lum2) {
                        bits = bits or (1L shl bitIdx)
                    }
                    bitIdx++
                }
            }
            java.lang.Long.toHexString(bits)
        } finally {
            if (small !== source) small.recycle()
        }
    }

    /**
     * Checks a pixel sample grid across the lower 80% of the screen (excluding the top 20% strip
     * where our visible Top-Center orb sits) to reliably detect FLAG_SECURE black screen frames.
     */
    fun isLikelyFlagSecureFrame(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 16 || h < 16) return false
        var nonBlackPixels = 0
        val steps = 10
        for (gx in 1 until steps) {
            val x = (w * gx) / steps
            // Start at gy = 2 (20% down) so the visible Top-Center floating orb never breaks detection
            for (gy in 2 until steps) {
                val y = (h * gy) / steps
                val pixel = bitmap.getPixel(x, y)
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                if (r > 8 || g > 8 || b > 8) {
                    nonBlackPixels++
                }
            }
        }
        return nonBlackPixels <= 2
    }

    fun renderAnnotatedBase64(
        source: Bitmap,
        nodes: List<UiNode>,
        drawMarks: Boolean = true,
        redactSecrets: Boolean = true,
        extraSensitiveRects: List<NodeRect> = emptyList(),
        targetShortEdge: Int = LIVE_STREAM_SHORT_EDGE,
        jpegQuality: Int = LIVE_JPEG_QUALITY,
        drawCoordinateGrid: Boolean = false
    ): String {
        // Scale by LONG edge (e.g. max 960px, matching Freedive's 1.5s-2.8s vision sweet spot)
        // so 2520x1080 displays become crisp 960x412 instead of bloated 2520x1080 (6,000+ vision tokens)!
        val longEdge = kotlin.math.max(source.width, source.height).coerceAtLeast(1)
        val clampedMaxEdge = targetShortEdge.coerceIn(512, 1024)
        val scale = if (longEdge > clampedMaxEdge) {
            clampedMaxEdge.toFloat() / longEdge.toFloat()
        } else {
            1f
        }
        val outW = (source.width * scale).toInt().coerceAtLeast(1)
        val outH = (source.height * scale).toInt().coerceAtLeast(1)

        val scaled = Bitmap.createScaledBitmap(source, outW, outH, true)
        val working = scaled.copy(Bitmap.Config.ARGB_8888, true)
        if (scaled !== source && scaled !== working) {
            scaled.recycle()
        }

        val canvas = Canvas(working)

        // Local Privacy Shield (inspired by Benson): paint opaque redaction bars over passwords,
        // OTPs, credit card numbers, and API keys BEFORE any screenshot bytes leave the phone!
        if (redactSecrets && (nodes.isNotEmpty() || extraSensitiveRects.isNotEmpty())) {
            redactSensitiveNodesOnCanvas(canvas, nodes, extraSensitiveRects, outW, outH)
        }

        // Subtle 0..1000 coordinate ruler along edges on sparse canvas screens (IG Story, TikTok, Games, Maps)
        // or unmarked frames so vision-action models nail exact pixel coordinates!
        if (drawCoordinateGrid || (!drawMarks && nodes.size < 8)) {
            drawNormalizedRulerTicks(canvas, outW, outH)
        }

        if (drawMarks && nodes.isNotEmpty()) {
            val scaleFactor = (outW.coerceAtMost(outH) / 768f).coerceIn(0.95f, 1.35f)
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * scaleFactor
                color = Color.argb(175, 56, 189, 248) // Skydive Sky Cyan
            }
            val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb(230, 15, 23, 42) // Crisp dark slate pill
            }
            val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * scaleFactor
                color = Color.rgb(56, 189, 248)
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 19f * scaleFactor
                isFakeBoldText = true
                textAlign = Paint.Align.CENTER
            }

            val placedBadges = ArrayList<RectF>(90)
            val interactiveNodes = nodes.filter { it.isClickable || it.isEditable || it.isVisualControl }.take(90)
            for (node in interactiveNodes) {
                val left = (node.boundsNorm.left / 1000f) * outW
                val top = (node.boundsNorm.top / 1000f) * outH
                val right = (node.boundsNorm.right / 1000f) * outW
                val bottom = (node.boundsNorm.bottom / 1000f) * outH
                val rect = RectF(left, top, right, bottom)
                canvas.drawRoundRect(rect, 8f, 8f, boxPaint)

                val label = node.somId.toString()
                val textW = textPaint.measureText(label)
                val badgeW = (textW + 14f * scaleFactor).coerceAtLeast(24f * scaleFactor)
                val badgeH = 23f * scaleFactor
                // Keep small icon glyphs (e.g. Sort ↑↓, Filter sliders, Close X, IG Story icons) completely visible!
                val isSmallTarget = rect.width() < badgeW + 6f || rect.height() < badgeH + 4f
                val baseX = (if (isSmallTarget) rect.centerX() - badgeW / 2f else left)
                    .coerceIn(2f, (outW - badgeW - 2f).coerceAtLeast(2f))
                val baseY = (if (isSmallTarget) {
                    if (top - badgeH - 2f >= 2f) top - badgeH - 2f else bottom + 2f
                } else {
                    top - 2f
                }).coerceIn(2f, (outH - badgeH - 2f).coerceAtLeast(2f))

                // 2D Badge Collision Avoidance: nudge away from previously placed badges on dense toolbars!
                val badgeRect = findNonOverlappingBadgeRect(
                    baseX = baseX,
                    baseY = baseY,
                    badgeW = badgeW,
                    badgeH = badgeH,
                    targetRect = rect,
                    outW = outW,
                    outH = outH,
                    placed = placedBadges
                )
                placedBadges.add(badgeRect)
                canvas.drawRoundRect(badgeRect, 6f, 6f, badgeBgPaint)
                canvas.drawRoundRect(badgeRect, 6f, 6f, badgeBorderPaint)
                canvas.drawText(label, badgeRect.centerX(), badgeRect.centerY() + (6.5f * scaleFactor), textPaint)
            }
        }

        val baos = ByteArrayOutputStream()
        working.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(55, 92), baos)
        working.recycle()
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private fun findNonOverlappingBadgeRect(
        baseX: Float,
        baseY: Float,
        badgeW: Float,
        badgeH: Float,
        targetRect: RectF,
        outW: Int,
        outH: Int,
        placed: List<RectF>
    ): RectF {
        val candidates = listOf(
            baseX to baseY,
            (targetRect.right - badgeW).coerceIn(2f, (outW - badgeW - 2f).coerceAtLeast(2f)) to baseY,
            baseX to (targetRect.bottom + 2f).coerceIn(2f, (outH - badgeH - 2f).coerceAtLeast(2f)),
            baseX to (targetRect.top - badgeH - 3f).coerceIn(2f, (outH - badgeH - 2f).coerceAtLeast(2f)),
            (baseX + badgeW + 3f).coerceIn(2f, (outW - badgeW - 2f).coerceAtLeast(2f)) to baseY,
            (baseX - badgeW - 3f).coerceIn(2f, (outW - badgeW - 2f).coerceAtLeast(2f)) to baseY
        )
        for ((cx, cy) in candidates) {
            val r = RectF(cx, cy, cx + badgeW, cy + badgeH)
            if (placed.none { RectF.intersects(it, r) }) {
                return r
            }
        }
        return RectF(baseX, baseY, baseX + badgeW, baseY + badgeH)
    }

    fun redactBitmapIfEnabled(source: Bitmap): Bitmap {
        val redact = runCatching {
            com.skydive.fold.SkydiveApp.instance.configStore.config.value.enablePrivacyRedaction
        }.getOrDefault(true)
        if (!redact) return source
        val nodes = LatestUiSnapshotStore.nodes
        val extra = LatestUiSnapshotStore.extraSensitiveRects
        if (nodes.isEmpty() && extra.isEmpty()) return source
        val working = if (source.isMutable) source else source.copy(Bitmap.Config.ARGB_8888, true)
        redactSensitiveNodesOnCanvas(Canvas(working), nodes, extra, working.width, working.height)
        return working
    }

    fun renderWithNormalizedRuler(scaledBitmap: Bitmap): Bitmap {
        val target = if (scaledBitmap.isMutable) {
            scaledBitmap
        } else {
            scaledBitmap.copy(Bitmap.Config.ARGB_8888, true)
        }
        drawNormalizedRulerTicks(Canvas(target), target.width, target.height)
        return target
    }

    private fun drawNormalizedRulerTicks(canvas: Canvas, outW: Int, outH: Int) {
        val s = (kotlin.math.min(outW, outH) / 310f).coerceIn(1f, 1.75f)
        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 56, 189, 248)
            strokeWidth = 1.6f * s
        }
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(175, 15, 23, 42)
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 241, 245, 249)
            textSize = 13.5f * s
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        val tickLen = 11f * s
        val edgeInset = 12f * s
        val halfPillW = 16f * s
        val pillH = 16f * s
        val halfPillH = 8f * s
        val pillW = 32f * s
        val corner = 4f * s
        val baselineOffset = 12.5f * s
        // All-4-edge (Top, Bottom, Left, Right) 0..1000 proportional calibration ticks so
        // vision models locate exact (x, y) coordinates anywhere on large unfolded screens without parallax!
        for (norm in 100..900 step 100) {
            val x = (norm / 1000f) * outW
            val y = (norm / 1000f) * outH
            // Top & Bottom ticks
            canvas.drawLine(x, 0f, x, tickLen, tickPaint)
            canvas.drawLine(x, outH - tickLen, x, outH.toFloat(), tickPaint)
            // Left & Right ticks
            canvas.drawLine(0f, y, tickLen, y, tickPaint)
            canvas.drawLine(outW - tickLen, y, outW.toFloat(), y, tickPaint)

            if (norm % 200 == 0 || norm == 500) {
                val txt = norm.toString()
                // Top & Bottom labels
                canvas.drawRoundRect(RectF(x - halfPillW, edgeInset, x + halfPillW, edgeInset + pillH), corner, corner, pillPaint)
                canvas.drawText(txt, x, edgeInset + baselineOffset, labelPaint)
                val bottomTop = outH - edgeInset - pillH
                canvas.drawRoundRect(RectF(x - halfPillW, bottomTop, x + halfPillW, outH - edgeInset), corner, corner, pillPaint)
                canvas.drawText(txt, x, bottomTop + baselineOffset, labelPaint)
                // Left & Right labels
                val vTop = y - halfPillH
                val vBot = y + halfPillH
                canvas.drawRoundRect(RectF(edgeInset, vTop, edgeInset + pillW, vBot), corner, corner, pillPaint)
                canvas.drawText(txt, edgeInset + halfPillW, vTop + baselineOffset, labelPaint)
                val rightLeft = outW - edgeInset - pillW
                canvas.drawRoundRect(RectF(rightLeft, vTop, outW - edgeInset, vBot), corner, corner, pillPaint)
                canvas.drawText(txt, rightLeft + halfPillW, vTop + baselineOffset, labelPaint)
            }
        }
    }

    private fun redactSensitiveNodesOnCanvas(
        canvas: Canvas,
        nodes: List<UiNode>,
        extraSensitiveRects: List<NodeRect>,
        outW: Int,
        outH: Int
    ) {
        val rectsFromNodes = nodes.filter { n ->
            UiTreePruner.isSensitiveSecretText(n.text, n.isPassword) ||
                UiTreePruner.isSensitiveSecretText(n.contentDescription, false)
        }.map { it.boundsNorm }

        val allSensitiveRects = (rectsFromNodes + extraSensitiveRects).distinct()
        if (allSensitiveRects.isEmpty()) return

        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(12, 16, 28)
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = Color.rgb(244, 63, 94) // Subtle rose privacy accent
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(248, 250, 252)
            textSize = 13f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }

        for (b in allSensitiveRects) {
            val left = ((b.left / 1000f) * outW - 4f).coerceAtLeast(0f)
            val top = ((b.top / 1000f) * outH - 4f).coerceAtLeast(0f)
            val right = ((b.right / 1000f) * outW + 4f).coerceAtMost(outW.toFloat())
            val bottom = ((b.bottom / 1000f) * outH + 4f).coerceAtMost(outH.toFloat())
            val rect = RectF(left, top, right, bottom)
            canvas.drawRoundRect(rect, 8f, 8f, maskPaint)
            canvas.drawRoundRect(rect, 8f, 8f, borderPaint)
            if (rect.width() >= 60f && rect.height() >= 18f) {
                canvas.drawText("PRIVATE", rect.centerX(), rect.centerY() + 4.5f, labelPaint)
            }
        }
    }
}
