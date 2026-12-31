package com.taikoris.rhythmos

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

internal enum class ThemeMode(val label: String) {
    System("System"),
    Light("Light"),
    Dark("Dark"),
}

/** Accent colours; [dark] is used on dark surfaces, [light] keeps contrast on light ones. */
internal enum class AccentTheme(val label: String, val dark: Color, val light: Color, val onAccent: Color) {
    Amber("Amber", Color(0xFFFFC17A), Color(0xFF9A5B13), Color(0xFF332416)),
    Teal("Teal", Color(0xFF6FE3D2), Color(0xFF00796B), Color(0xFF06302B)),
    Violet("Violet", Color(0xFFC4A8FF), Color(0xFF6A3EC9), Color(0xFF2A1650)),
    Rose("Rose", Color(0xFFFFA4B8), Color(0xFFB81F4D), Color(0xFF3D0A1B)),
    Green("Green", Color(0xFF9BE15D), Color(0xFF3E7C1F), Color(0xFF1C3308)),
}

internal data class RhythmosPalette(
    val background: Color,
    val surface: Color,
    val raised: Color,
    val ink: Color,
    val secondary: Color,
    val outline: Color,
)

private val DarkPalette = RhythmosPalette(
    background = Color(0xFF101114),
    surface = Color(0xFF191B20),
    raised = Color(0xFF252831),
    ink = Color(0xFFF5F3EF),
    secondary = Color(0xFFBEC3CE),
    outline = Color(0xFF797F89),
)

private val LightPalette = RhythmosPalette(
    background = Color(0xFFF7F4EE),
    surface = Color(0xFFFFFFFF),
    raised = Color(0xFFECE7DC),
    ink = Color(0xFF1C1A16),
    secondary = Color(0xFF5B5F68),
    outline = Color(0xFF8A8F99),
)

/**
 * Appearance choices, persisted and applied immediately. The app-wide colour
 * values in MainActivity are Compose state, so [apply] recomposes every screen
 * that reads them — no restart needed.
 */
internal class ThemeSettings(context: Context) {
    private val preferences = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    var mode by mutableStateOf(
        ThemeMode.entries.firstOrNull { it.name == preferences.getString("theme_mode", null) }
            ?: ThemeMode.Dark,
    )
        private set
    /** Animated Canvas visual behind Now Playing artwork (default on). */
    var canvasEnabled by mutableStateOf(preferences.getBoolean("canvas_visual", true))
        private set
    var accent by mutableStateOf(
        AccentTheme.entries.firstOrNull { it.name == preferences.getString("accent_theme", null) }
            ?: AccentTheme.Amber,
    )
        private set

    fun isDark(systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.System -> systemDark
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }

    fun updateMode(value: ThemeMode) {
        mode = value
        preferences.edit().putString("theme_mode", value.name).apply()
    }

    fun updateCanvasEnabled(value: Boolean) {
        canvasEnabled = value
        preferences.edit().putBoolean("canvas_visual", value).apply()
    }

    fun updateAccent(value: AccentTheme) {
        accent = value
        preferences.edit().putString("accent_theme", value.name).apply()
    }

    /** Pushes the current choice into the app-wide colour state. */
    fun apply(systemDark: Boolean) {
        val dark = isDark(systemDark)
        val palette = if (dark) DarkPalette else LightPalette
        Background = palette.background
        Surface = palette.surface
        Raised = palette.raised
        Ink = palette.ink
        Secondary = palette.secondary
        Outline = palette.outline
        Amber = if (dark) accent.dark else accent.light
        OnAmber = if (dark) accent.onAccent else Color.White
    }
}
