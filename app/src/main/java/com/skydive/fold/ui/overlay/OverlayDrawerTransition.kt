package com.skydive.fold.ui.overlay

enum class OverlayDrawerPhase {
    HIDDEN,
    OPEN,
    CLOSING
}

data class OverlayDrawerSnapshot(
    val phase: OverlayDrawerPhase = OverlayDrawerPhase.HIDDEN,
    val windowAttached: Boolean = false,
    val keepComposed: Boolean = false,
    val detachNow: Boolean = false,
    val closeGeneration: Int = 0
)

object OverlayCommandCopy {
    const val BANKING_CHIP = "Banking"
    const val BANKING_CHIP_DESCRIPTION = "Banking Safe Mode"
}

object OverlayDrawerMotion {
    const val OPEN_MS = 240
    const val CLOSE_MS = 180
    const val OPEN_START_SCALE = 0.90f
    const val CLOSE_END_SCALE = 0.92f
    const val OPEN_START_TRANSLATION_DP = -12f
    const val CLOSE_END_TRANSLATION_DP = -10f
    const val ORB_TAP_SCALE = 0.93f
}

/**
 * Keeps the command overlay window attached until the close animation finishes.
 * A reopen during close bumps nothing except phase, so a stale exit callback cannot detach.
 */
class OverlayDrawerTransitionMachine(
    animationsEnabled: Boolean = true
) {
    var animationsEnabled: Boolean = animationsEnabled
        private set

    var snapshot: OverlayDrawerSnapshot = OverlayDrawerSnapshot()
        private set

    fun setAnimationsEnabled(enabled: Boolean) {
        animationsEnabled = enabled
    }

    fun open(): OverlayDrawerSnapshot {
        snapshot = snapshot.copy(
            phase = OverlayDrawerPhase.OPEN,
            windowAttached = true,
            keepComposed = true,
            detachNow = false
        )
        return snapshot
    }

    fun close(): OverlayDrawerSnapshot {
        if (snapshot.phase == OverlayDrawerPhase.HIDDEN) {
            snapshot = snapshot.copy(detachNow = false)
            return snapshot
        }
        val nextGeneration = snapshot.closeGeneration + 1
        snapshot = if (!animationsEnabled) {
            OverlayDrawerSnapshot(
                phase = OverlayDrawerPhase.HIDDEN,
                windowAttached = false,
                keepComposed = false,
                detachNow = true,
                closeGeneration = nextGeneration
            )
        } else {
            snapshot.copy(
                phase = OverlayDrawerPhase.CLOSING,
                windowAttached = true,
                keepComposed = true,
                detachNow = false,
                closeGeneration = nextGeneration
            )
        }
        return snapshot
    }

    fun reset(): OverlayDrawerSnapshot {
        snapshot = OverlayDrawerSnapshot(closeGeneration = snapshot.closeGeneration)
        return snapshot
    }

    fun onCloseAnimationFinished(generation: Int): OverlayDrawerSnapshot {
        if (snapshot.phase != OverlayDrawerPhase.CLOSING || snapshot.closeGeneration != generation) {
            snapshot = snapshot.copy(detachNow = false)
            return snapshot
        }
        snapshot = snapshot.copy(
            phase = OverlayDrawerPhase.HIDDEN,
            windowAttached = false,
            keepComposed = false,
            detachNow = true
        )
        return snapshot
    }
}
