package com.mediahub.grabber

import android.content.Context

/**
 * A curated set of modern accent palettes.
 *
 * Each palette carries **two** accent pairs:
 *  - [accent] / [accent2] for the dark theme, tuned against `values-night/colors.xml` `bg` (#121D36);
 *  - [accentLight] / [accent2Light] for the light theme, darkened until they clear WCAG AA
 *    (>= 4.5:1) against `values/colors.xml` `bg` (#F5F5F7).
 *
 * The light pair exists because a single bright accent cannot be legible on both backgrounds.
 * `AppColors` picks the right pair from the current night mode.
 */
data class Palette(
    val key: String,
    val name: String,
    val accent: Int,        // dark theme primary accent (ARGB)
    val accentDeep: Int,    // pressed / deep accent
    val accent2: Int,       // dark theme secondary / highlight tint
    val gradientStart: Int, // CTA + glow gradient start
    val gradientEnd: Int,   // CTA + glow gradient end
    val accentLight: Int,   // light theme primary accent (AA vs #F5F5F7)
    val accent2Light: Int   // light theme secondary accent (AA vs #F5F5F7)
) {
    val isDefault: Boolean get() = key == Palettes.DEFAULT

    fun accentFor(night: Boolean): Int = if (night) accent else accentLight
    fun accent2For(night: Boolean): Int = if (night) accent2 else accent2Light
}

object Palettes {
    const val DEFAULT = "rose"

    val ALL: List<Palette> = listOf(
        Palette(
            key = "rose", name = "Rose Pink",
            accent = 0xFFB3436B.toInt(), accentDeep = 0xFF8C2F52.toInt(),
            accent2 = 0xFF6A8EB4.toInt(),
            gradientStart = 0xFFB3436B.toInt(), gradientEnd = 0xFFD4668A.toInt(),
            accentLight = 0xFF9E3A5E.toInt(), accent2Light = 0xFF5A7A9E.toInt()
        ),
        Palette(
            key = "indigo", name = "Indigo",
            accent = 0xFF6366F1.toInt(), accentDeep = 0xFF4338CA.toInt(),
            accent2 = 0xFF818CF8.toInt(),
            gradientStart = 0xFF6366F1.toInt(), gradientEnd = 0xFF818CF8.toInt(),
            accentLight = 0xFF5C5EE0.toInt(), accent2Light = 0xFF6068B9.toInt()
        ),
        Palette(
            key = "sky", name = "Sky Blue",
            accent = 0xFF0EA5E9.toInt(), accentDeep = 0xFF0369A1.toInt(),
            accent2 = 0xFF38BDF8.toInt(),
            gradientStart = 0xFF0EA5E9.toInt(), gradientEnd = 0xFF38BDF8.toInt(),
            accentLight = 0xFF0B7FB5.toInt(), accent2Light = 0xFF1A7FB8.toInt()
        ),
        Palette(
            key = "emerald", name = "Emerald",
            accent = 0xFF10B981.toInt(), accentDeep = 0xFF047857.toInt(),
            accent2 = 0xFF34D399.toInt(),
            gradientStart = 0xFF10B981.toInt(), gradientEnd = 0xFF34D399.toInt(),
            accentLight = 0xFF0A7D57.toInt(), accent2Light = 0xFF1E7C5A.toInt()
        ),
        Palette(
            key = "amber", name = "Amber",
            accent = 0xFFF59E0B.toInt(), accentDeep = 0xFFB45309.toInt(),
            accent2 = 0xFFFBBF24.toInt(),
            gradientStart = 0xFFF59E0B.toInt(), gradientEnd = 0xFFFBBF24.toInt(),
            accentLight = 0xFFB37509.toInt(), accent2Light = 0xFF9A6B0A.toInt()
        ),
        Palette(
            key = "crimson", name = "Red",
            accent = 0xFFEF4444.toInt(), accentDeep = 0xFFB91C1C.toInt(),
            accent2 = 0xFFF87171.toInt(),
            gradientStart = 0xFFEF4444.toInt(), gradientEnd = 0xFFF87171.toInt(),
            accentLight = 0xFFCE3427.toInt(), accent2Light = 0xFFB74D43.toInt()
        ),
        Palette(
            key = "violet", name = "Violet",
            accent = 0xFF8B5CF6.toInt(), accentDeep = 0xFF6D28D9.toInt(),
            accent2 = 0xFFA78BFA.toInt(),
            gradientStart = 0xFF8B5CF6.toInt(), gradientEnd = 0xFFA78BFA.toInt(),
            accentLight = 0xFF7048D4.toInt(), accent2Light = 0xFF6B5FB0.toInt()
        ),
        Palette(
            key = "pink", name = "Pink",
            accent = 0xFFEC4899.toInt(), accentDeep = 0xFFBE185D.toInt(),
            accent2 = 0xFFF472B6.toInt(),
            gradientStart = 0xFFEC4899.toInt(), gradientEnd = 0xFFF472B6.toInt(),
            accentLight = 0xFFC2357B.toInt(), accent2Light = 0xFFA8508E.toInt()
        )
    )

    fun byKey(key: String): Palette = ALL.firstOrNull { it.key == key } ?: ALL.first()
    fun indexOf(key: String): Int = ALL.indexOfFirst { it.key == key }.coerceAtLeast(0)
}

/** Persisted palette selection, integrated with the existing [Prefs] store. */
object PalettePrefs {
    fun selected(ctx: Context): Palette = Palettes.byKey(Prefs.paletteKey(ctx))

    fun setSelected(ctx: Context, key: String) {
        Prefs.setPaletteKey(ctx, key)
        AppColors.applyPalette(selected(ctx), ctx, animate = true)
    }
}
