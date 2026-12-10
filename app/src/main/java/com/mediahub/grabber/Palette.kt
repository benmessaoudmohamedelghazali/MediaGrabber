package com.mediahub.grabber

import android.content.Context

/**
 * A curated set of modern accent palettes. Each palette drives the app's
 * accent color, its gradient, and the secondary tint. The selected palette is
 * persisted in [Prefs] and applied live (with an animated color transition) by
 * [AppColors].
 */
data class Palette(
    val key: String,
    val name: String,
    val accent: Int,        // primary accent (ARGB)
    val accentDeep: Int,    // pressed / deep accent
    val accent2: Int,       // secondary / highlight tint
    val gradientStart: Int, // CTA + glow gradient start
    val gradientEnd: Int    // CTA + glow gradient end
) {
    val isDefault: Boolean get() = key == Palettes.DEFAULT
}

object Palettes {
    const val DEFAULT = "crimson"

    val ALL: List<Palette> = listOf(
        Palette(
            key = "crimson", name = "Crimson",
            accent = 0xFFE0392B.toInt(), accentDeep = 0xFFA82020.toInt(),
            accent2 = 0xFFFF6B5E.toInt(),
            gradientStart = 0xFFE0392B.toInt(), gradientEnd = 0xFFFF6B5E.toInt()
        ),
        Palette(
            key = "aurora", name = "Aurora",
            accent = 0xFF0EA5A4.toInt(), accentDeep = 0xFF0B7A78.toInt(),
            accent2 = 0xFF2DD4BF.toInt(),
            gradientStart = 0xFF0EA5A4.toInt(), gradientEnd = 0xFF2DD4BF.toInt()
        ),
        Palette(
            key = "sunset", name = "Sunset",
            accent = 0xFFF97316.toInt(), accentDeep = 0xFFC2410C.toInt(),
            accent2 = 0xFFFB7185.toInt(),
            gradientStart = 0xFFF97316.toInt(), gradientEnd = 0xFFFB7185.toInt()
        ),
        Palette(
            key = "indigo", name = "Indigo",
            accent = 0xFF6366F1.toInt(), accentDeep = 0xFF4338CA.toInt(),
            accent2 = 0xFF818CF8.toInt(),
            gradientStart = 0xFF6366F1.toInt(), gradientEnd = 0xFF8B5CF6.toInt()
        ),
        Palette(
            key = "mint", name = "Mint",
            accent = 0xFF10B981.toInt(), accentDeep = 0xFF047857.toInt(),
            accent2 = 0xFF34D399.toInt(),
            gradientStart = 0xFF10B981.toInt(), gradientEnd = 0xFF34D399.toInt()
        ),
        Palette(
            key = "graphite", name = "Graphite",
            accent = 0xFF64748B.toInt(), accentDeep = 0xFF334155.toInt(),
            accent2 = 0xFF94A3B8.toInt(),
            gradientStart = 0xFF64748B.toInt(), gradientEnd = 0xFF0F172A.toInt()
        )
    )

    fun byKey(key: String): Palette = ALL.firstOrNull { it.key == key } ?: ALL.first()
    fun indexOf(key: String): Int = ALL.indexOfFirst { it.key == key }.coerceAtLeast(0)
}

/** Persisted palette selection, integrated with the existing [Prefs] store. */
object PalettePrefs {
    private const val K_PALETTE = "accent_palette"

    fun selected(ctx: Context): Palette =
        Palettes.byKey(Prefs.paletteKey(ctx))

    fun setSelected(ctx: Context, key: String) {
        Prefs.setPaletteKey(ctx, key)
        AppColors.applyPalette(selected(ctx), ctx, animate = true)
    }
}
