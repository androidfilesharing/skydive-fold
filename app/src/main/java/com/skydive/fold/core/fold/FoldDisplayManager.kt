package com.skydive.fold.core.fold

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

enum class FoldPosture(val label: String) {
    STANDARD("Phone"),
    COVER_FOLDED("Cover"),
    MAIN_UNFOLDED("Unfolded"),
    TABLETOP("Flex / Tabletop")
}

data class DisplayGeometry(
    val widthPx: Int = 1080,
    val heightPx: Int = 2400,
    val densityDpi: Int = 420,
    val posture: FoldPosture = FoldPosture.STANDARD,
    val hingeCenterXPx: Int? = null,
    val hingeCenterYPx: Int? = null
) {
    val isExpandedScreen: Boolean
        get() {
            val smallestDp = (minOf(widthPx, heightPx) * 160f) / densityDpi.coerceAtLeast(160)
            return smallestDp >= 580f || posture == FoldPosture.MAIN_UNFOLDED || posture == FoldPosture.TABLETOP
        }

    val hasHinge: Boolean
        get() = hingeCenterXPx != null || hingeCenterYPx != null

    /**
     * Converts absolute screen pixel coordinates into device-independent 0..1000 normalized space.
     * Works for foldable cover/inner displays and standard single-screen phones.
     */
    fun toNormalized(xPx: Int, yPx: Int): Pair<Int, Int> {
        val w = widthPx.coerceAtLeast(1)
        val h = heightPx.coerceAtLeast(1)
        val xNorm = ((xPx.toFloat() / w) * 1000f).roundToInt().coerceIn(0, 1000)
        val yNorm = ((yPx.toFloat() / h) * 1000f).roundToInt().coerceIn(0, 1000)
        return xNorm to yNorm
    }

    fun toPixels(xNorm: Int, yNorm: Int): Pair<Float, Float> {
        val x = (xNorm.coerceIn(0, 1000) / 1000f) * widthPx.coerceAtLeast(1)
        val y = (yNorm.coerceIn(0, 1000) / 1000f) * heightPx.coerceAtLeast(1)
        return x to y
    }
}

class FoldDisplayManager {
    private val _geometry = MutableStateFlow(DisplayGeometry())
    val geometry: StateFlow<DisplayGeometry> = _geometry.asStateFlow()

    @Volatile
    private var lastHalfOpened: Boolean = false

    @Volatile
    private var lastHasFoldingFeature: Boolean = false

    fun updateMetrics(
        widthPx: Int,
        heightPx: Int,
        densityDpi: Int,
        isHalfOpened: Boolean? = null,
        hasFoldingFeature: Boolean? = null,
        hingeCenterXPx: Int? = null,
        hingeCenterYPx: Int? = null
    ) {
        if (widthPx <= 0 || heightPx <= 0) return
        val smallestDp = (minOf(widthPx, heightPx) * 160f) / densityDpi.coerceAtLeast(160)
        val folding = hasFoldingFeature ?: lastHasFoldingFeature
        lastHasFoldingFeature = folding
        val halfOpened = when {
            isHalfOpened != null -> isHalfOpened
            smallestDp < 580f -> false
            else -> lastHalfOpened
        }
        lastHalfOpened = halfOpened
        val posture = when {
            halfOpened -> FoldPosture.TABLETOP
            smallestDp >= 580f -> FoldPosture.MAIN_UNFOLDED
            folding -> FoldPosture.COVER_FOLDED
            else -> FoldPosture.STANDARD
        }
        val next = DisplayGeometry(
            widthPx = widthPx,
            heightPx = heightPx,
            densityDpi = densityDpi.coerceAtLeast(160),
            posture = posture,
            hingeCenterXPx = hingeCenterXPx,
            hingeCenterYPx = hingeCenterYPx
        )
        if (next != _geometry.value) {
            _geometry.value = next
        }
    }

    fun updatePostureOnly(isHalfOpened: Boolean, hasFoldingFeature: Boolean = true) {
        val cur = _geometry.value
        updateMetrics(
            cur.widthPx,
            cur.heightPx,
            cur.densityDpi,
            isHalfOpened,
            hasFoldingFeature,
            cur.hingeCenterXPx,
            cur.hingeCenterYPx
        )
    }
}
