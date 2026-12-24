package com.example.weatherwidget

import android.content.Context
import androidx.core.content.edit
import java.util.Locale

data class Location(val lat: Double, val lon: Double) {

    // Fixed format: Double.toString() can give "1.0E-4", which APIs don't accept
    val latText: String get() = "%.4f".format(Locale.US, lat)
    val lonText: String get() = "%.4f".format(Locale.US, lon)

    override fun toString() = "$latText, $lonText"

    companion object {
        /** Used when no location has been entered: MIT, in Cambridge, Massachusetts. */
        val DEFAULT = Location(42.3601, -71.0942)

        /** Reads "latitude, longitude" in decimal degrees, the format map apps copy. Null if it isn't a valid location. */
        fun parse(text: String): Location? {
            val parts = text.trim().removeSurrounding("(", ")").split(",").map { it.trim().toDoubleOrNull() }
            if (parts.size != 2) return null
            val lat = parts[0]?.takeIf { it in -90.0..90.0 } ?: return null
            val lon = parts[1]?.takeIf { it in -180.0..180.0 } ?: return null
            return Location(lat, lon)
        }
    }
}

/**
 * API keys and location, entered on the settings screen and shared by all widgets.
 * Kept in the app's private storage and left out of backups (res/xml/data_extraction_rules.xml).
 *
 * A key built into the APK (see embedKeys in app/build.gradle.kts) is used until one is entered.
 */
data class AppSettings(
    val owmKey: String,
    /** Only needed for the radar screen's base map. */
    val cartoKey: String,
    /** The location that was entered, or null if none was. Use [place] to fetch data. */
    val location: Location?,
) {
    val place: Location get() = location ?: Location.DEFAULT

    /** Whether there's enough to fetch a forecast. */
    val isComplete: Boolean get() = owmKey.isNotBlank()

    fun save(context: Context) = prefs(context).edit {
        putString(OWM_KEY, owmKey)
        putString(CARTO_KEY, cartoKey)
        putString(LOCATION, location?.toString())
    }

    companion object {
        private const val OWM_KEY = "owm_api_key"
        private const val CARTO_KEY = "carto_api_key"
        private const val LOCATION = "location"

        private fun prefs(context: Context) =
            context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

        fun load(context: Context): AppSettings = prefs(context).let { p ->
            AppSettings(
                owmKey = p.getString(OWM_KEY, null) ?: BuildConfig.OWM_API_KEY,
                cartoKey = p.getString(CARTO_KEY, null) ?: BuildConfig.CARTO_API_KEY,
                location = p.getString(LOCATION, null)?.let { Location.parse(it) },
            )
        }
    }
}
