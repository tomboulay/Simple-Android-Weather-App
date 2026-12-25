package com.example.weatherwidget

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * One data point on the chart.
 *
 * [tempF] is the temperature at [epoch].
 * [rainInPerHr] and [snowInPerHr] are average rates (inches per hour of liquid water)
 * over [periodStart]..[periodEnd]. Using rates, not totals, keeps the 1-hour
 * and 3-hour data on the same right-hand axis.
 */
data class ForecastPoint(
    val epoch: Long,
    val tempF: Float,
    val rainInPerHr: Float,
    val snowInPerHr: Float,
    val periodStart: Long,
    val periodEnd: Long,
) {
    val precipInPerHr: Float get() = rainInPerHr + snowInPerHr
}

data class SunEvent(val epoch: Long, val isRise: Boolean)

/** Low and high for a whole calendar day. [epochDay] is as in [java.time.LocalDate.toEpochDay]. */
data class DayTemps(val epochDay: Long, val lowF: Float, val highF: Float)

/** Why the last fetch failed, saved so the widget can say so. [message] is shown when there's no forecast yet. */
enum class FetchError(val message: String) {
    NO_KEY("Tap to add your OpenWeather API key"),
    BAD_KEY("OpenWeather rejected the API key. Check it in Settings, and its One Call 4.0 subscription."),
    OTHER("Couldn't load the forecast. Will try again.");

    /** [detail] is a short reason to show with the message. It must never contain a URL or key. */
    fun writeTo(prefs: MutablePreferences, detail: String? = null) {
        prefs[KEY] = name
        if (detail == null) prefs.remove(DETAIL) else prefs[DETAIL] = detail
    }

    /** The message, plus the saved reason if there is one. */
    fun describe(prefs: Preferences): String =
        prefs[DETAIL]?.let { "$message ($it)" } ?: message

    companion object {
        private val KEY = stringPreferencesKey("last_error")
        private val DETAIL = stringPreferencesKey("last_error_detail")

        fun from(prefs: Preferences): FetchError? = entries.firstOrNull { it.name == prefs[KEY] }

        fun clear(prefs: MutablePreferences) {
            prefs.remove(KEY)
            prefs.remove(DETAIL)
        }
    }
}

/**
 * An active National Weather Service alert, as a span of time on the chart.
 * [end] is null when the NWS gives no end time ("until further notice").
 */
data class WeatherAlert(
    val event: String,       // e.g. "Winter Storm Warning"
    val severity: String,    // Extreme, Severe, Moderate, Minor or Unknown
    val start: Long,         // epoch seconds
    val end: Long?,
) {
    enum class Level { WARNING, WATCH, ADVISORY }

    /** Warnings (and emergencies) are drawn darkest, watches lighter, everything else lightest. */
    val level: Level
        get() = when {
            event.endsWith("Warning") || event.endsWith("Emergency") -> Level.WARNING
            event.endsWith("Watch") -> Level.WATCH
            else -> Level.ADVISORY
        }
}

data class Forecast(
    val points: List<ForecastPoint>,
    val sunEvents: List<SunEvent>,
    val dayTemps: List<DayTemps>,
    val fetchedAt: Long,
    /** Saved with [writeAlerts], not [writeTo]. */
    val alerts: List<WeatherAlert> = emptyList(),
) {

    /** A short warning to show above the chart when the data is old or the key stopped working. */
    fun staleNote(error: FetchError?, nowSec: Long = System.currentTimeMillis() / 1000): String? {
        val age = nowSec - fetchedAt
        val updated = when {
            fetchedAt <= 0L || age < STALE_AFTER_SEC -> null
            age < 48 * 3600L -> "Updated ${(age + 1800) / 3600}h ago"
            else -> "Updated ${age / 86400}d ago"
        }
        val key = when (error) {
            FetchError.NO_KEY -> "No API key"
            FetchError.BAD_KEY -> "API key rejected"
            else -> null
        }
        return listOfNotNull(key, updated).joinToString(" · ").ifEmpty { null }
    }

    fun writeTo(prefs: MutablePreferences) {
        prefs[POINTS] = points.joinToString(";") {
            "${it.epoch}:${it.tempF}:${it.rainInPerHr}:${it.snowInPerHr}:${it.periodStart}:${it.periodEnd}"
        }
        prefs[SUN] = sunEvents.joinToString(";") { "${it.epoch}:${if (it.isRise) "R" else "S"}" }
        prefs[DAY_TEMPS] = dayTemps.joinToString(";") { "${it.epochDay}:${it.lowF}:${it.highF}" }
        prefs[FETCHED_AT] = fetchedAt
    }

    companion object {
        /** Hours shown left of the "now" line (real data from One Call 4.0 history). */
        const val PAST_HOURS = 6L

        /** Hours shown right of the "now" line (3 days). */
        const val AHEAD_HOURS = 72L

        /** Updates are hourly, so data older than this means at least one was missed. */
        private const val STALE_AFTER_SEC = 90 * 60L

        // New key because the saved format changed; old data is ignored until the next fetch
        private val POINTS = stringPreferencesKey("points_v3")
        private val SUN = stringPreferencesKey("sun_events")
        private val DAY_TEMPS = stringPreferencesKey("day_temps")
        private val FETCHED_AT = longPreferencesKey("fetched_at")
        private val ALERTS = stringPreferencesKey("nws_alerts")

        fun clear(prefs: MutablePreferences) {
            prefs.remove(POINTS)
            prefs.remove(SUN)
            prefs.remove(DAY_TEMPS)
            prefs.remove(FETCHED_AT)
            prefs.remove(ALERTS)
        }

        /**
         * Alerts are saved separately from the forecast, so they can be updated
         * even when the OpenWeather fetch fails. Saved as JSON because event names
         * can contain any characters.
         */
        fun writeAlerts(prefs: MutablePreferences, alerts: List<WeatherAlert>) {
            val arr = JSONArray()
            alerts.forEach { a ->
                arr.put(JSONObject().apply {
                    put("event", a.event)
                    put("severity", a.severity)
                    put("start", a.start)
                    if (a.end != null) put("end", a.end)
                })
            }
            prefs[ALERTS] = arr.toString()
        }

        fun readAlerts(prefs: Preferences): List<WeatherAlert> = try {
            val arr = JSONArray(prefs[ALERTS] ?: "[]")
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                WeatherAlert(
                    event = o.getString("event"),
                    severity = o.optString("severity", "Unknown"),
                    start = o.getLong("start"),
                    end = if (o.has("end")) o.getLong("end") else null,
                )
            }
        } catch (e: JSONException) {
            emptyList()
        }

        fun from(prefs: Preferences): Forecast? {
            val points = prefs[POINTS].orEmpty().split(";").mapNotNull { entry ->
                val p = entry.split(":")
                if (p.size != 6) return@mapNotNull null
                ForecastPoint(
                    epoch = p[0].toLongOrNull() ?: return@mapNotNull null,
                    tempF = p[1].toFloatOrNull() ?: return@mapNotNull null,
                    rainInPerHr = p[2].toFloatOrNull() ?: return@mapNotNull null,
                    snowInPerHr = p[3].toFloatOrNull() ?: return@mapNotNull null,
                    periodStart = p[4].toLongOrNull() ?: return@mapNotNull null,
                    periodEnd = p[5].toLongOrNull() ?: return@mapNotNull null,
                )
            }
            if (points.size < 2) return null

            val sun = prefs[SUN].orEmpty().split(";").mapNotNull { entry ->
                val p = entry.split(":")
                if (p.size != 2) return@mapNotNull null
                val epoch = p[0].toLongOrNull() ?: return@mapNotNull null
                SunEvent(epoch, isRise = p[1] == "R")
            }
            val dayTemps = prefs[DAY_TEMPS].orEmpty().split(";").mapNotNull { entry ->
                val p = entry.split(":")
                if (p.size != 3) return@mapNotNull null
                DayTemps(
                    epochDay = p[0].toLongOrNull() ?: return@mapNotNull null,
                    lowF = p[1].toFloatOrNull() ?: return@mapNotNull null,
                    highF = p[2].toFloatOrNull() ?: return@mapNotNull null,
                )
            }
            return Forecast(points, sun, dayTemps, prefs[FETCHED_AT] ?: 0L, readAlerts(prefs))
        }
    }
}
