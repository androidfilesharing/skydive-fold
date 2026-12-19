package com.skydive.fold.core.fold

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

data class OrbSlot(
    val x: Int,
    val y: Int,
    val name: String
)

/**
 * Pure-Kotlin geometry planner for the fixed-size Skydive Floating Orb:
 * - Default home slot is Top-Center (cleanly below status bar & camera punch-hole).
 * - Automatically dodges away if an interactive button, icon, or search bar sits underneath it,
 *   while ignoring giant full-screen feed/scroll containers so it never jitters needlessly.
 * - Smoothly returns to Top-Center once the top-center zone is clear again.
 */
object OrbPositionPlanner {

    fun candidateSlots(
        screenW: Int,
        screenH: Int,
        orbSizePx: Int,
        topSafeY: Int,
        edgeMarginPx: Int
    ): List<OrbSlot> {
        val safeW = screenW.coerceAtLeast(orbSizePx + edgeMarginPx * 2)
        val safeH = screenH.coerceAtLeast(orbSizePx + topSafeY + 64)
        return candidateSlots(screenW, screenH, orbSizePx, topSafeY, edgeMarginPx, hingeCenterXPx = null)
    }

    fun candidateSlots(
        screenW: Int,
        screenH: Int,
        orbSizePx: Int,
        topSafeY: Int,
        edgeMarginPx: Int,
        hingeCenterXPx: Int?
    ): List<OrbSlot> {
        val safeW = screenW.coerceAtLeast(orbSizePx + edgeMarginPx * 2)
        val safeH = screenH.coerceAtLeast(orbSizePx + topSafeY + 64)
        // Offset only when a real hinge is reported, so standard phones stay truly centered.
        val hingeOffset = if (hingeCenterXPx != null) (orbSizePx * 0.85f).toInt() else 0
        val centerX = (((safeW - orbSizePx) / 2) + hingeOffset)
            .coerceIn(edgeMarginPx, safeW - orbSizePx - edgeMarginPx)
        val rightX = (safeW - orbSizePx - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val leftX = edgeMarginPx
        val yTop = topSafeY.coerceIn(0, safeH - orbSizePx)
        val yBelowBar = (topSafeY + (orbSizePx * 1.25f).toInt()).coerceIn(yTop, safeH - orbSizePx)

        return listOf(
            OrbSlot(centerX, yTop, "top_center"),
            OrbSlot(rightX, yTop, "top_right"),
            OrbSlot(leftX, yTop, "top_left"),
            OrbSlot(rightX, yBelowBar, "upper_right"),
            OrbSlot(leftX, yBelowBar, "upper_left")
        )
    }

    /**
     * Filters raw Accessibility bounds down to genuine interactive controls (buttons, icons, tabs,
     * search bars) and excludes massive full-screen background containers (RecyclerView, ViewPager).
     */
    fun filterInteractiveObstacles(
        rawRects: List<PixelRect>,
        screenW: Int,
        screenH: Int,
        maxRelevantY: Int
    ): List<PixelRect> {
        val maxControlWidth = (screenW * 0.92f).toInt()
        val maxControlHeight = (screenH * 0.14f).toInt().coerceAtLeast(180)
        val minSize = 24
        return rawRects.filter { r ->
            r.width in minSize..maxControlWidth &&
                r.height in minSize..maxControlHeight &&
                r.top < maxRelevantY &&
                r.bottom > 0 &&
                r.right > 0 &&
                r.left < screenW
        }
    }

    fun chooseBestSlot(
        screenW: Int,
        screenH: Int,
        orbSizePx: Int,
        topSafeY: Int,
        edgeMarginPx: Int,
        rawInteractiveRects: List<PixelRect>
    ): OrbSlot {
        val slots = candidateSlots(screenW, screenH, orbSizePx, topSafeY, edgeMarginPx)
        val maxRelevantY = (slots.maxOf { it.y } + orbSizePx + 60)
        val obstacles = filterInteractiveObstacles(rawInteractiveRects, screenW, screenH, maxRelevantY)
        if (obstacles.isEmpty()) return slots.first()

        // Slight inward inset (14%) so the orb's transparent glow margin doesn't trigger false dodges
        val inset = (orbSizePx * 0.14f).toInt()

        var bestSlot = slots.first()
        var lowestOverlapArea = Long.MAX_VALUE

        for (slot in slots) {
            val orbRect = PixelRect(
                left = slot.x + inset,
                top = slot.y + inset,
                right = slot.x + orbSizePx - inset,
                bottom = slot.y + orbSizePx - inset
            )
            var totalOverlap = 0L
            for (ob in obstacles) {
                totalOverlap += intersectionArea(orbRect, ob)
            }
            if (totalOverlap == 0L) {
                return slot
            }
            if (totalOverlap < lowestOverlapArea) {
                lowestOverlapArea = totalOverlap
                bestSlot = slot
            }
        }
        return bestSlot
    }

    /**
     * Checks if an upcoming AI tap/type point would collide with the orb's current position,
     * and if so returns a safe slot away from the tap target.
     */
    fun chooseDodgeSlotForPoint(
        currentX: Int,
        currentY: Int,
        targetX: Int,
        targetY: Int,
        screenW: Int,
        screenH: Int,
        orbSizePx: Int,
        topSafeY: Int,
        edgeMarginPx: Int
    ): OrbSlot? {
        val pad = (orbSizePx * 0.35f).toInt()
        val collides = targetX in (currentX - pad)..(currentX + orbSizePx + pad) &&
            targetY in (currentY - pad)..(currentY + orbSizePx + pad)
        if (!collides) return null

        val tapBox = PixelRect(
            left = targetX - pad,
            top = targetY - pad,
            right = targetX + pad,
            bottom = targetY + pad
        )
        val slots = candidateSlots(screenW, screenH, orbSizePx, topSafeY, edgeMarginPx)
        return slots.firstOrNull { slot ->
            val orbRect = PixelRect(slot.x, slot.y, slot.x + orbSizePx, slot.y + orbSizePx)
            intersectionArea(orbRect, tapBox) == 0L
        } ?: slots.last()
    }

    fun isNearTopCenter(
        x: Int,
        y: Int,
        screenW: Int,
        orbSizePx: Int,
        topSafeY: Int
    ): Boolean {
        val centerX = (screenW - orbSizePx) / 2
        return abs(x - centerX) <= (orbSizePx * 0.75f).toInt() &&
            abs(y - topSafeY) <= (orbSizePx * 0.85f).toInt()
    }

    private fun intersectionArea(a: PixelRect, b: PixelRect): Long {
        val ix = min(a.right, b.right) - max(a.left, b.left)
        val iy = min(a.bottom, b.bottom) - max(a.top, b.top)
        return if (ix > 0 && iy > 0) ix.toLong() * iy.toLong() else 0L
    }
}
