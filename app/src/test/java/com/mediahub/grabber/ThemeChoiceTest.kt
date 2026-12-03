package com.mediahub.grabber

import androidx.appcompat.app.AppCompatDelegate
import org.junit.Assert.*
import org.junit.Test

class ThemeChoiceTest {
    @Test fun default_follows_system_and_unknown_preferences_are_safe() {
        assertEquals(ThemeChoice.SYSTEM, ThemeChoice.valid(null))
        assertEquals(ThemeChoice.SYSTEM, ThemeChoice.valid("unknown"))
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, ThemeChoice.nightMode("unknown"))
    }
    @Test fun all_three_theme_choices_map_to_distinct_supported_modes() {
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, ThemeChoice.nightMode("light"))
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, ThemeChoice.nightMode("dark"))
        assertEquals(3, ThemeChoice.values.map { ThemeChoice.nightMode(it) }.toSet().size)
    }
}
