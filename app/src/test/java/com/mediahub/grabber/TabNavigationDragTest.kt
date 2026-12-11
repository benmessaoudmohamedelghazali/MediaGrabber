package com.mediahub.grabber

import org.junit.Assert.assertEquals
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
}
