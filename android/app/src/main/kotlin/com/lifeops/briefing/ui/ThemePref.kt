package com.lifeops.briefing.ui

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Auto, Light or Dark, remembered on this phone and applied at once. */
object ThemePref {
    enum class Mode { Auto, Light, Dark }

    var mode by mutableStateOf(Mode.Auto)
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    fun load(context: Context) {
        mode = Mode.entries.firstOrNull { it.name == prefs(context).getString("theme", null) } ?: Mode.Auto
    }

    fun set(context: Context, value: Mode) {
        mode = value
        prefs(context).edit().putString("theme", value.name).apply()
    }

    @Composable
    fun isDark(): Boolean = when (mode) {
        Mode.Auto -> isSystemInDarkTheme()
        Mode.Light -> false
        Mode.Dark -> true
    }
}
