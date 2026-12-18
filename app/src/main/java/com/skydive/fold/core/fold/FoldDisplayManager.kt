package com.skydive.fold.core.fold

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

enum class FoldPosture(val label: String) {
    COVER_FOLDED("Cover 6.5\""),
    MAIN_UNFOLDED("Main 8.0\""),
    TABLETOP("Flex / Tabletop")
}

data class DisplayGeometry(
    val widthPx: Int = 1080,
    val heightPx: Int = 2520,
    val densityDpi: Int = 420,
    val posture: FoldPosture = FoldPosture.COVER_FOLDED
) {
    val isExpandedScreen: Boolean
        get() {
            val smallestDp = (minOf(widthPx, heightPx) * 160f) / densityDpi.coerceAtLeast(160)
            return smallestDp >= 580f || posture == FoldPosture.MAIN_UNFOLDED
        }

    /**
     * Converts absolute screen pixel coordinates into device-independent 0..1000 normalized space.
     * Ensures Z Fold 7 transitions (Cover 2520x1080 <-> Main 2184x1968) never misalign targets.
     */
    fun toNormalized(xPx: Int, yPx: Int): Pair<Int, Int> {
        val w = widthPx.coerceAtLeast(1)
        val h = heightPx.coerceAtLeast(1)
        val xNorm = ((xPx.toFloat() / w) * 1000f).roundToInt().coerceIn(0, 1000)
        val yNorm = ((yPx.toFloat() / h) * 1000f).roundToInt().coerceIn(0, 1000)
        return xNorm to yNorm
    }

    /**
     * Maps normalized 0..1000 coordinates back to exact current display pixels.
     */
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

    fun updateMetrics(
        widthPx: Int,
        heightPx: Int,
        densityDpi: Int,
        isHalfOpened: Boolean? = null
    ) {
        if (widthPx <= 0 || heightPx <= 0) return
        val smallestDp = (minOf(widthPx, heightPx) * 160f) / densityDpi.coerceAtLeast(160)
        // Clear sticky Tabletop state automatically when folded shut back to Cover 6.5" screen!
        val halfOpened = when {
            isHalfOpened != null -> isHalfOpened
            smallestDp < 580f -> false
            else -> lastHalfOpened
        }
        lastHalfOpened = halfOpened
        val posture = when {
            halfOpened -> FoldPosture.TABLETOP
            smallestDp >= 580f -> FoldPosture.MAIN_UNFOLDED
            else -> FoldPosture.COVER_FOLDED
        }
        val next = DisplayGeometry(
            widthPx = widthPx,
            heightPx = heightPx,
            densityDpi = densityDpi.coerceAtLeast(160),
            posture = posture
        )
        if (next != _geometry.value) {
            _geometry.value = next
        }
    }

    fun updatePostureOnly(isHalfOpened: Boolean) {
        val cur = _geometry.value
        updateMetrics(cur.widthPx, cur.heightPx, cur.densityDpi, isHalfOpened)
    }
}
