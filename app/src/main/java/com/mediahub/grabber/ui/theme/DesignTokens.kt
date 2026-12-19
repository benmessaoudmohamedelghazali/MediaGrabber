package com.mediahub.grabber.ui.theme

/**
 * Corner radius tokens for consistent rounded corners.
 *
 * PR 5: Defines the radius scale in DP.
 */
object DesignRadius {
    const val none = 0
    const val sm = 4       // Small elements: tags, badges
    const val md = 8       // Medium: buttons, inputs
    const val lg = 12      // Large: cards, dialogs
    const val xl = 16      // Extra large: modals
    const val full = 999   // Pills, avatars (effectively circular)
}

/**
 * Elevation/shadow tokens.
 *
 * PR 5: Defines elevation levels in DP.
 */
object DesignElevation {
    const val none = 0f
    const val sm = 2f      // Subtle lift
    const val md = 4f      // Cards
    const val lg = 8f      // Floating elements
    const val xl = 16f     // Dialogs, overlays
}

/**
 * Animation/transition tokens.
 *
 * PR 5: Standard durations and easing curves.
 */
object DesignMotion {
    const val durationFast = 150L    // ms — micro-interactions
    const val durationNormal = 300L  // ms — standard transitions
    const val durationSlow = 500L    // ms — major transitions

    // CSS easing equivalents for WebView
    const val easingStandard = "cubic-bezier(0.4, 0, 0.2, 1)"
    const val easingDecelerate = "cubic-bezier(0, 0, 0.2, 1)"
    const val easingAccelerate = "cubic-bezier(0.4, 0, 1, 1)"
}
