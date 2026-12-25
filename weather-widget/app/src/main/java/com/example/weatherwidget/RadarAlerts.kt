package com.example.weatherwidget

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Picks and formats the alerts for the banner at the top of the radar screen. */
object RadarAlerts {

    /**
     * Warnings (including emergencies) and watches in effect right now.
     * Advisories and statements are left out. Warnings come first, then whichever ends soonest.
     */
    fun current(alerts: List<WeatherAlert>, nowSec: Long): List<WeatherAlert> =
        alerts
            .filter { it.level != WeatherAlert.Level.ADVISORY }
            .filter { it.start <= nowSec && (it.end == null || it.end > nowSec) }
            .sortedWith(compareBy({ it.level.ordinal }, { it.end ?: Long.MAX_VALUE }))

    /**
     * JSON for the page's showAlerts(): [{"event", "level", "until"}].
     * Times are formatted here, in the phone's time zone and language.
     */
    fun toJson(
        alerts: List<WeatherAlert>,
        nowSec: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val today = Instant.ofEpochSecond(nowSec).atZone(zone).toLocalDate()
        val timeOnly = DateTimeFormatter.ofPattern("h:mm a", locale)
        val dayAndTime = DateTimeFormatter.ofPattern("EEE h:mm a", locale)

        val arr = JSONArray()
        alerts.forEach { a ->
            val until = a.end?.let { end ->
                val t = Instant.ofEpochSecond(end).atZone(zone)
                "until " + t.format(if (t.toLocalDate() == today) timeOnly else dayAndTime)
            } ?: "until further notice"
            arr.put(JSONObject().apply {
                put("event", a.event)
                put("level", if (a.level == WeatherAlert.Level.WARNING) "warning" else "watch")
                put("until", until)
            })
        }
        return arr.toString()
    }
}
