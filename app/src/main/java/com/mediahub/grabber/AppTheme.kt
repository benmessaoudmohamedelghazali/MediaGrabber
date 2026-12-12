package com.mediahub.grabber

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

object ThemeChoice {
    const val SYSTEM = "system"
    const val LIGHT = "light"
    const val DARK = "dark"
    val values = listOf(SYSTEM, LIGHT, DARK)
    fun valid(value: String?): String = value?.takeIf { it in values } ?: SYSTEM
    fun nightMode(value: String?): Int = when (valid(value)) {
        LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
        DARK -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }
}

object AppTheme {
    private const val KEY = "appearance_theme"
    fun selected(ctx: Context): String = ThemeChoice.valid(ctx.getSharedPreferences("grabber_prefs", 0).getString(KEY, ThemeChoice.SYSTEM))
    fun apply(ctx: Context) { AppCompatDelegate.setDefaultNightMode(ThemeChoice.nightMode(selected(ctx))) }
    fun choose(ctx: Context, choice: String) {
        ctx.getSharedPreferences("grabber_prefs", 0).edit().putString(KEY, ThemeChoice.valid(choice)).apply()
        apply(ctx)
        AppColors.init(ctx.applicationContext)
    }
}
