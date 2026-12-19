package com.mediahub.grabber.ui.theme

/**
 * Spacing tokens for consistent layout.
 *
 * PR 5: 4px baseline grid. All spacing derives from this unit.
 * Use these instead of magic numbers in layouts.
 *
 * Usage in XML: `@dimen/spacing_md` (define in dimens.xml)
 * Usage in code: `DesignSpacing.md` (pixels, convert to dp as needed)
 */
object DesignSpacing {
    private const val BASE = 4

    val xs = BASE               // 4px — tight spacing, icon padding
    val sm = BASE * 2           // 8px — small gaps, list item padding
    val md = BASE * 3           // 12px — medium gaps, card padding
    val lg = BASE * 4           // 16px — large gaps, section spacing
    val xl = BASE * 6           // 24px — extra large, screen padding
    val xxl = BASE * 8          // 32px — hero spacing
    val xxxl = BASE * 12        // 48px — major section breaks

    // Component-specific
    val cardPadding = md
    val listItemVertical = sm
    val listItemHorizontal = lg
    val buttonPaddingHorizontal = lg
    val buttonPaddingVertical = md
    val inputPaddingHorizontal = md
    val inputPaddingVertical = sm
}
