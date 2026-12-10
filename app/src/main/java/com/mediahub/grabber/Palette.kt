package com.mediahub.grabber

import android.content.Context

/**
 * A curated set of modern accent palettes.
 *
 * Each palette carries **two** accent pairs:
 *  - [accent] / [accent2] for the dark theme, tuned against `values-night/colors.xml` `bg` (#0B0B0E);
 *  - [accentLight] / [accent2Light] for the light theme, darkened until they clear WCAG AA
 *    (>= 4.5:1) against `values/colors.xml` `bg` (#F5F5F7).
 *
 * The light pair exists because a single bright accent cannot be legible on both backgrounds:
 * the raw dark-theme accents measure 2.33–4.48:1 on the light background. `AppColors` picks the
 * right pair from the current night mode, and `scripts/palette_contrast_test.py` fails CI if any
 * pair drops below AA on its own background.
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
    const val DEFAULT = "crimson"

    val ALL: List<Palette> = listOf(
        Palette(
            key = "crimson", name = "Crimson",
            accent = 0xFFFF453A.toInt(), accentDeep = 0xFFA82020.toInt(),
            accent2 = 0xFFFF6B5E.toInt(),
            gradientStart = 0xFFFF453A.toInt(), gradientEnd = 0xFFFF6B5E.toInt(),
            accentLight = 0xFFCE3427.toInt(), accent2Light = 0xFFB74D43.toInt()
        ),
        Palette(
            key = "aurora", name = "Aurora",
            accent = 0xFF0EA5A4.toInt(), accentDeep = 0xFF0B7A78.toInt(),
            accent2 = 0xFF2DD4BF.toInt(),
            gradientStart = 0xFF0EA5A4.toInt(), gradientEnd = 0xFF2DD4BF.toInt(),
            accentLight = 0xFF0A7B7A.toInt(), accent2Light = 0xFF1A7A6E.toInt()
        ),
        Palette(
            key = "sunset", name = "Sunset",
            accent = 0xFFF97316.toInt(), accentDeep = 0xFFC2410C.toInt(),
            accent2 = 0xFFFB7185.toInt(),
            gradientStart = 0xFFF97316.toInt(), gradientEnd = 0xFFFB7185.toInt(),
            accentLight = 0xFFB3520F.toInt(), accent2Light = 0xFFAF4F5D.toInt()
        ),
        Palette(
            key = "indigo", name = "Indigo",
            accent = 0xFF666AFA.toInt(), accentDeep = 0xFF4338CA.toInt(),
            accent2 = 0xFF818CF8.toInt(),
            gradientStart = 0xFF666AFA.toInt(), gradientEnd = 0xFF8B5CF6.toInt(),
            accentLight = 0xFF5C5EE0.toInt(), accent2Light = 0xFF6068B9.toInt()
        ),
        Palette(
            key = "mint", name = "Mint",
            accent = 0xFF10B981.toInt(), accentDeep = 0xFF047857.toInt(),
            accent2 = 0xFF34D399.toInt(),
            gradientStart = 0xFF10B981.toInt(), gradientEnd = 0xFF34D399.toInt(),
            accentLight = 0xFF0A7D57.toInt(), accent2Light = 0xFF1E7C5A.toInt()
        ),
        Palette(
            key = "graphite", name = "Graphite",
            accent = 0xFF6C7D96.toInt(), accentDeep = 0xFF334155.toInt(),
            accent2 = 0xFF94A3B8.toInt(),
            gradientStart = 0xFF6C7D96.toInt(), gradientEnd = 0xFF0F172A.toInt(),
            accentLight = 0xFF617086.toInt(), accent2Light = 0xFF66707E.toInt()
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
