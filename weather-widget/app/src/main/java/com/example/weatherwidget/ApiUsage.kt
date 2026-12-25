package com.example.weatherwidget

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import java.time.LocalDate

/**
 * Counts today's requests to each online service, for the settings screen.
 * The counts start again at midnight in the phone's time zone.
 */
object ApiUsage {

    enum class Api(val label: String) {
        OWM_ONE_CALL("OpenWeather One Call 4.0"),
        OWM_FORECAST("OpenWeather 3-hour forecast"),
        OWM_TILES("OpenWeather map tiles"),
        CARTO("CARTO base map tiles"),
        RAINVIEWER("RainViewer radar"),
        IOWA_STATE("Iowa State radar forecast"),
        NWS("National Weather Service alerts");

        companion object {
            /** The service a URL belongs to, or null if it isn't one of them. */
            fun of(url: Uri): Api? {
                val host = url.host?.lowercase() ?: return null
                fun isAt(domain: String) = host == domain || host.endsWith(".$domain")
                return when {
                    host == "tile.openweathermap.org" -> OWM_TILES
                    isAt("openweathermap.org") ->
                        if (url.path.orEmpty().contains("/onecall")) OWM_ONE_CALL else OWM_FORECAST
                    isAt("cartocdn.com") -> CARTO
                    isAt("rainviewer.com") -> RAINVIEWER
                    host == "mesonet.agron.iastate.edu" -> IOWA_STATE
                    host == "api.weather.gov" -> NWS
                    else -> null
                }
            }
        }
    }

    private const val DAY = "day"

    private fun prefs(context: Context) =
        context.getSharedPreferences("api_usage", Context.MODE_PRIVATE)

    /** Adds one request. Only the service's name and the count are saved, never the URL. */
    @Synchronized
    fun count(context: Context, url: Uri) {
        val api = Api.of(url) ?: return
        val p = prefs(context)
        val today = LocalDate.now().toString()
        val newDay = p.getString(DAY, null) != today
        val before = if (newDay) 0 else p.getInt(api.name, 0)
        p.edit {
            if (newDay) clear()
            putString(DAY, today)
            putInt(api.name, before + 1)
        }
    }

    /** Today's count for every service, including those not used yet. */
    @Synchronized
    fun today(context: Context): Map<Api, Int> {
        val p = prefs(context)
        val current = p.getString(DAY, null) == LocalDate.now().toString()
        return Api.entries.associateWith { if (current) p.getInt(it.name, 0) else 0 }
    }
}
