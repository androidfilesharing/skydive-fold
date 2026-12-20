package com.skydive.fold

import com.skydive.fold.ui.overlay.OverlayCommandCopy
import com.skydive.fold.ui.overlay.OverlayDrawerPhase
import com.skydive.fold.ui.overlay.OverlayDrawerTransitionMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayDrawerTransitionTest {

    @Test
    fun openThenCloseKeepsWindowAttachedUntilExitFinishes() {
        val machine = OverlayDrawerTransitionMachine(animationsEnabled = true)

        val opened = machine.open()
        assertEquals(OverlayDrawerPhase.OPEN, opened.phase)
        assertTrue(opened.windowAttached)
        assertTrue(opened.keepComposed)

        val closing = machine.close()
        assertEquals(OverlayDrawerPhase.CLOSING, closing.phase)
        assertTrue(closing.windowAttached)
        assertTrue(closing.keepComposed)
        assertFalse(closing.detachNow)

        val finished = machine.onCloseAnimationFinished(closing.closeGeneration)
        assertEquals(OverlayDrawerPhase.HIDDEN, finished.phase)
        assertFalse(finished.windowAttached)
        assertFalse(finished.keepComposed)
        assertTrue(finished.detachNow)
    }

    @Test
    fun reopenDuringCloseCancelsPendingDetach() {
        val machine = OverlayDrawerTransitionMachine(animationsEnabled = true)
        machine.open()
        val closing = machine.close()
        val staleGeneration = closing.closeGeneration

        val reopened = machine.open()
        assertEquals(OverlayDrawerPhase.OPEN, reopened.phase)
        assertTrue(reopened.windowAttached)
        assertTrue(reopened.keepComposed)
        assertFalse(reopened.detachNow)

        val staleFinish = machine.onCloseAnimationFinished(staleGeneration)
        assertEquals(OverlayDrawerPhase.OPEN, staleFinish.phase)
        assertTrue(staleFinish.windowAttached)
        assertFalse(staleFinish.detachNow)
    }

    @Test
    fun disabledSystemAnimationsHideAndDetachImmediately() {
        val machine = OverlayDrawerTransitionMachine(animationsEnabled = false)
        machine.open()
        val closed = machine.close()
        assertEquals(OverlayDrawerPhase.HIDDEN, closed.phase)
        assertFalse(closed.windowAttached)
        assertTrue(closed.detachNow)
    }

    @Test
    fun overlayBankingChipUsesEnglishLabel() {
        assertEquals("Banking", OverlayCommandCopy.BANKING_CHIP)
        assertEquals("Banking Safe Mode", OverlayCommandCopy.BANKING_CHIP_DESCRIPTION)
        assertFalse(OverlayCommandCopy.BANKING_CHIP.contains("m-Banking"))
        assertFalse(OverlayCommandCopy.BANKING_CHIP_DESCRIPTION.contains("m-Banking"))
    }
}
