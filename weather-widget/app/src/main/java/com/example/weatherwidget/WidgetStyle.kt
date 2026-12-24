package com.example.weatherwidget

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.graphics.Color
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

enum class BgColor(val label: String, val hint: String) {
    SYSTEM(
        "System colors",
        "Matches your wallpaper colors and light or dark mode. Always solid."
    ),
    WHITE(
        "White",
        "Dark text and lines. At low opacity, best on light wallpapers."
    ),
    DARK(
        "Dark",
        "Light text and lines. At low opacity, best on dark wallpapers."
    ),
}

/**
 * Background settings for one widget, saved in that widget's Glance state
 * alongside its forecast. Each widget on the home screen has its own.
 */
data class WidgetStyle(
    val color: BgColor = BgColor.SYSTEM,
    /** 0 = fully transparent, 1 = solid. Ignored for SYSTEM. */
    val opacity: Float = 1f,
) {

    /** Whether the chart should use dark text and lines. */
    fun darkInk(context: Context): Boolean = when (color) {
        BgColor.WHITE -> true
        BgColor.DARK -> false
        BgColor.SYSTEM -> !isNightMode(context)
    }

    /**
     * Below this opacity the wallpaper shows through enough that text gets a soft
     * outline to stay readable.
     */
    val needsTextShadow: Boolean get() = color != BgColor.SYSTEM && opacity < 0.5f

    /** Background color for WHITE and DARK, with the chosen opacity applied. */
    val backgroundColor: Color
        get() = when (color) {
            BgColor.WHITE -> Color.White.copy(alpha = opacity)
            BgColor.DARK -> DARK_BG.copy(alpha = opacity)
            BgColor.SYSTEM -> Color.Unspecified
        }

    fun writeTo(prefs: MutablePreferences) {
        prefs[COLOR] = color.name
        prefs[OPACITY] = opacity
    }

    companion object {
        val DARK_BG = Color(0xFF0A0A0A)

        private val COLOR = stringPreferencesKey("bg_color")
        private val OPACITY = floatPreferencesKey("bg_opacity")

        fun from(prefs: Preferences) = WidgetStyle(
            color = prefs[COLOR]?.let { name -> BgColor.entries.firstOrNull { it.name == name } }
                ?: BgColor.SYSTEM,
            opacity = (prefs[OPACITY] ?: 1f).coerceIn(0f, 1f),
        )

        fun isNightMode(context: Context) =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
    }
}
