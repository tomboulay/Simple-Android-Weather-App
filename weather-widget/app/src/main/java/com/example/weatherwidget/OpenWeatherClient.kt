package com.example.weatherwidget

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * OpenWeather calls used by the widget:
 *  - One Call 4.0, 1-hour timeline: past hours and the next 48 hours, hourly
 *  - One Call 4.0, 1-day timeline: sunrise, sunset, low and high for each day
 *  - 5 day / 3 hour forecast (free product): fills hours 48-72, which the hourly
 *    timeline doesn't reach
 *
 * Docs: https://openweathermap.org/api/one-call-4 and https://openweathermap.org/forecast5
 */
class OpenWeatherClient(
    private val apiKey: String,
    place: Location,
    /** Called for every request OpenWeather answers, including with an error. The URL contains the key. */
    private val onCall: (Uri) -> Unit = {},
) {

    /** An error response from OpenWeather. Its message is safe to log: it never has the URL or key. */
    class HttpException(val code: Int) : IOException("OpenWeather returned HTTP $code")

    private companion object {
        const val BASE = "https://api.openweathermap.org"
        const val MM_PER_INCH = 25.4
        const val HOUR = 3600L

        /** Safety limit on pages; every page is a separate billed call. */
        const val MAX_HOURLY_PAGES = 5
    }

    private val location = "lat=${place.latText}&lon=${place.lonText}"

    /**
     * Hourly data from [startSec] until at least [untilSec] (or until the forecast ends).
     * The timeline returns up to 20 records per call and gives a `next` URL for the rest.
     */
    suspend fun hourly(startSec: Long, untilSec: Long): List<ForecastPoint> {
        val out = mutableListOf<ForecastPoint>()
        var url: String? = "$BASE/data/4.0/onecall/timeline/1h?$location&start=$startSec"
        var pages = 0

        while (url != null && pages < MAX_HOURLY_PAGES) {
            val json = JSONObject(get(url))
            val data = json.getJSONArray("data")
            for (i in 0 until data.length()) {
                val r = data.getJSONObject(i)
                val dt = r.getLong("dt")
                out += ForecastPoint(
                    epoch = dt,
                    tempF = r.getDouble("temp").toFloat(),
                    rainInPerHr = (mm(r, "rain", "1h") / MM_PER_INCH).toFloat(),
                    snowInPerHr = (mm(r, "snow", "1h") / MM_PER_INCH).toFloat(),
                    periodStart = dt - HOUR / 2,
                    periodEnd = dt + HOUR / 2,
                )
            }
            pages++
            val latest = out.maxOfOrNull { it.epoch }
            url = if (latest == null || latest >= untilSec) null else json.opt("next") as? String
        }
        return out.distinctBy { it.epoch }.sortedBy { it.epoch }
    }

    class Daily(val sunEvents: List<SunEvent>, val dayTemps: List<DayTemps>)

    /** Sunrise, sunset, low and high for [days] days, starting at [startSec]. */
    suspend fun daily(startSec: Long, days: Int): Daily {
        val json = JSONObject(
            get("$BASE/data/4.0/onecall/timeline/1day?$location&start=$startSec&cnt=$days")
        )
        val data = json.getJSONArray("data")
        val records = (0 until data.length()).map { data.getJSONObject(it) }

        val sun = records.flatMap { r ->
            listOfNotNull(
                r.optLong("sunrise", 0L).takeIf { it > 0 }?.let { SunEvent(it, isRise = true) },
                r.optLong("sunset", 0L).takeIf { it > 0 }?.let { SunEvent(it, isRise = false) },
            )
        }.distinct().sortedBy { it.epoch }

        // The date is the one at the forecast's location, which may not be in the phone's time zone
        val zone: ZoneId = if (json.has("timezone_offset")) {
            ZoneOffset.ofTotalSeconds(json.getInt("timezone_offset"))
        } else {
            ZoneId.systemDefault()
        }
        val temps = records.mapNotNull { r ->
            val dt = r.optLong("dt", 0L)
            val low = r.optJSONObject("temp")?.optDouble("min") ?: Double.NaN
            val high = r.optJSONObject("temp")?.optDouble("max") ?: Double.NaN
            if (dt <= 0L || low.isNaN() || high.isNaN()) return@mapNotNull null
            DayTemps(
                epochDay = Instant.ofEpochSecond(dt).atZone(zone).toLocalDate().toEpochDay(),
                lowF = low.toFloat(),
                highF = high.toFloat(),
            )
        }.distinctBy { it.epochDay }

        return Daily(sun, temps)
    }

    /** 3-hour steps for the next 5 days. Each value covers the 3 hours ending at `dt`. */
    suspend fun threeHourly(): List<ForecastPoint> {
        val json = JSONObject(get("$BASE/data/2.5/forecast?$location"))
        val list = json.getJSONArray("list")
        return (0 until list.length()).map { i ->
            val item = list.getJSONObject(i)
            val dt = item.getLong("dt")
            ForecastPoint(
                epoch = dt,
                tempF = item.getJSONObject("main").getDouble("temp").toFloat(),
                // 3-hour totals -> average rates
                rainInPerHr = (mm(item, "rain", "3h") / 3.0 / MM_PER_INCH).toFloat(),
                snowInPerHr = (mm(item, "snow", "3h") / 3.0 / MM_PER_INCH).toFloat(),
                periodStart = dt - 3 * HOUR,
                periodEnd = dt,
            )
        }.sortedBy { it.epoch }
    }

    /**
     * Reads e.g. `"rain": {"1h": 0.4}` or `"snow": {"3h": 1.2}` in mm.
     * The fields are only present when there's precipitation of that type.
     * Snow is given as liquid water, not as snow depth.
     */
    private fun mm(record: JSONObject, type: String, key: String): Double {
        val v = record.optJSONObject(type)?.optDouble(key, 0.0) ?: 0.0
        return if (v.isNaN()) 0.0 else v
    }

    /**
     * GET with units and the API key added. The `next` URLs OpenWeather returns
     * may not carry them, so they are added when missing. Those URLs can also start with
     * `http://`, which Android blocks and which would expose the key, so HTTPS is forced.
     */
    private suspend fun get(rawUrl: String): String = withContext(Dispatchers.IO) {
        var u = rawUrl.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
        if (!u.contains("units=")) u += "&units=imperial"
        if (!u.contains("appid=")) u += "&appid=${Uri.encode(apiKey)}"

        val conn = URL(u).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        try {
            val code = conn.responseCode
            onCall(Uri.parse(u))
            if (code != HttpURLConnection.HTTP_OK) {
                // Don't include the URL: it contains the API key
                throw HttpException(code)
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
