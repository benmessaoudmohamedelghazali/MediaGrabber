package com.mediahub.grabber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pure bottom-nav drag direction maths.
 *
 * The v3.9.2 build shipped an inverted gesture: the old `LiquidNavBar` used `+dx`, so dragging
 * right advanced to the *next* tab. The sign convention now lives in a single pure function,
 * [TabNavigation.navDragStep], so it is fixed and locked here rather than "fixed by eye" twice.
 *
 * Convention: the finger travels with the content — dragging right reveals the previous section.
 */
class TabNavigationDragTest {

    private val tab = 100f // one nav segment width in px

    @Test fun draggingRightGoesToThePreviousSection() {
        // dx > 0 (finger right) => step -1 (previous). This is the inversion that was missing.
        assertEquals(-1, TabNavigation.navDragStep(40f, tab, rtl = false))
    }

    @Test fun draggingLeftGoesToTheNextSection() {
        assertEquals(1, TabNavigation.navDragStep(-40f, tab, rtl = false))
    }

    @Test fun belowThresholdIsNoStep() {
        // Small jitters must not jump a section.
        assertEquals(0, TabNavigation.navDragStep(5f, tab, rtl = false))
        assertEquals(0, TabNavigation.navDragStep(-5f, tab, rtl = false))
        assertEquals(0, TabNavigation.navDragStep(0f, tab, rtl = false))
    }

    @Test fun exactlyOneStepNeverMultiJumps() {
        // Even a large drag yields a single step — no roundToInt multi-section jumps.
        assertEquals(-1, TabNavigation.navDragStep(3.5f * tab, tab, rtl = false))
        assertEquals(1, TabNavigation.navDragStep(-3.5f * tab, tab, rtl = false))
    }

    @Test fun rtlMirrorsTheDirection() {
        // In RTL the same physical drag reads the opposite way: right => next, left => previous.
        assertEquals(1, TabNavigation.navDragStep(40f, tab, rtl = true))
        assertEquals(-1, TabNavigation.navDragStep(-40f, tab, rtl = true))
    }

    @Test fun rtlStillNoStepBelowThreshold() {
        assertEquals(0, TabNavigation.navDragStep(5f, tab, rtl = true))
    }

    @Test fun nonPositiveTabWidthIsSafe() {
        assertEquals(0, TabNavigation.navDragStep(40f, 0f, rtl = false))
        assertEquals(0, TabNavigation.navDragStep(40f, -1f, rtl = false))
    }

    // --- Target-selection maths (the two blockers: resolveCurrent + step-by-position) ---
    // targets = [0, 1, 3]: the real drag pages. Gallery (2) is tap-only and excluded.

    @Test fun resolveNearestTargetReturnsTheTabNotTheDistance() {
        // The old minOfOrNull bug returned the *distance* (0) here, making every non-zero screen
        // resolve to target 0. minByOrNull must return the element itself.
        val targets = listOf(0, 1, 3)
        assertEquals(1, TabNavigation.resolveNearestTarget(1, targets))
        assertEquals(3, TabNavigation.resolveNearestTarget(3, targets))
        assertEquals(0, TabNavigation.resolveNearestTarget(0, targets))
    }

    @Test fun resolveNearestTargetSnapsStaleIndexToARealPage() {
        val targets = listOf(0, 1, 3)
        // Gallery (2) is not a drag target; it must snap to a real page, never stay at 2.
        val snapped = TabNavigation.resolveNearestTarget(2, targets)
        assertTrue(snapped in targets)
    }

    @Test fun resolveNearestTargetEmptyIsSafe() {
        assertEquals(0, TabNavigation.resolveNearestTarget(1, emptyList()))
    }

    @Test fun stepTargetWalksByPositionNotRawIndex() {
        val targets = listOf(0, 1, 3)
        // From each target, both directions. Crucially Browse(1) -> +1 must reach Downloads(3),
        // crossing the excluded Gallery(2). The old `it == cur + step` could not step over 2.
        assertEquals(1, TabNavigation.stepTarget(0, 1, targets))   // Grab -> Browse
        assertEquals(3, TabNavigation.stepTarget(1, 1, targets))   // Browse -> Downloads (the fix)
        assertEquals(0, TabNavigation.stepTarget(1, -1, targets))  // Browse -> Grab
        assertEquals(1, TabNavigation.stepTarget(3, -1, targets))  // Downloads -> Browse
    }

    @Test fun stepTargetEndsClampInsteadOfJumping() {
        val targets = listOf(0, 1, 3)
        // Left end: stepping back from Grab stays on Grab (no negative/wrap jump).
        assertEquals(0, TabNavigation.stepTarget(0, -1, targets))
        // Right end: stepping forward from Downloads stays on Downloads.
        assertEquals(3, TabNavigation.stepTarget(3, 1, targets))
    }

    @Test fun stepTargetNonTargetCurrentCoercesToFirst() {
        val targets = listOf(0, 1, 3)
        // A non-target current (e.g. stale 2) coerces indexOf to 0, then steps from there.
        assertEquals(1, TabNavigation.stepTarget(2, 1, targets))
        assertEquals(0, TabNavigation.stepTarget(2, -1, targets))
    }

    @Test fun stepTargetEmptyReturnsCurrent() {
        assertEquals(2, TabNavigation.stepTarget(2, 1, emptyList()))
    }
}
