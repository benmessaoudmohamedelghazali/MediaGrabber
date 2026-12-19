package com.mediahub.grabber.ui.theme

import android.graphics.Color

/**
 * Design tokens for the MediaGrabber UI.
 *
 * PR 5: Formalizes the approved WebView design system into typed constants.
 * These tokens ensure consistency across native Android views, WebView HTML,
 * and any future Compose migrations.
 *
 * Usage:
 *   - Native views: `Color.valueOf(DesignColors.primary)`
 *   - WebView CSS: `var(--primary-color)` in app_ui.html
 *   - Compose (future): `Color(DesignColors.primary)`
 */
object DesignColors {
    // Primary palette (dark theme, approved in v5.x)
    const val primary = "#6366F1"          // Indigo 500 — action buttons, links
    const val primaryDark = "#4F46E5"      // Indigo 600 — pressed state
    const val primaryLight = "#818CF8"     // Indigo 400 — hover/accent

    // Background layers
    const val background = "#0F0F23"       // Deep navy — main background
    const val surface = "#1A1A2E"          // Card/container background
    const val surfaceElevated = "#252540"  // Elevated surfaces, dialogs

    // Text
    const val textPrimary = "#F1F5F9"      // Slate 100 — main text
    const val textSecondary = "#94A3B8"    // Slate 400 — secondary text
    const val textMuted = "#64748B"        // Slate 500 — disabled/placeholder

    // Status colors
    const val success = "#10B981"          // Emerald 500 — success/done
    const val warning = "#F59E0B"          // Amber 500 — warnings/paused
    const val error = "#EF4444"            // Red 500 — errors/failed
    const val info = "#3B82F6"             // Blue 500 — info/running

    // Borders and dividers
    const val border = "#334155"           // Slate 700 — subtle borders
    const val divider = "#1E293B"          // Slate 800 — section dividers

    // Job status colors (match DownloadService notification states)
    const val statusQueued = "#64748B"     // Slate 500
    const val statusRunning = "#3B82F6"    // Blue 500
    const val statusPaused = "#F59E0B"     // Amber 500
    const val statusDone = "#10B981"       // Emerald 500
    const val statusFailed = "#EF4444"     // Red 500
    const val statusCanceled = "#94A3B8"   // Slate 400

    fun toAndroid(colorHex: String): Int = Color.parseColor(colorHex)
}
