package com.example.weatherwidget

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * Active National Weather Service alerts (warnings, watches, advisories) for
 * the chosen location, from the NWS API. Free, no key needed. US only: anywhere else,
 * NWS answers with an error.
 * Docs: https://www.weather.gov/documentation/services-web-api
 */
object AlertsClient {

    suspend fun fetch(
        place: Location,
        nowSec: Long = System.currentTimeMillis() / 1000,
        /** Called for every request NWS answers, including with an error. */
        onCall: (Uri) -> Unit = {},
    ): List<WeatherAlert> =
        withContext(Dispatchers.IO) {
            val url = "https://api.weather.gov/alerts/active?status=actual&point=${place.latText},${place.lonText}"
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", Config.NWS_USER_AGENT)   // required by NWS
            conn.setRequestProperty("Accept", "application/geo+json")
            try {
                val code = conn.responseCode
                onCall(Uri.parse(url))
                if (code != HttpURLConnection.HTTP_OK) throw IOException("NWS returned HTTP $code")
                parse(conn.inputStream.bufferedReader().use { it.readText() }, nowSec)
            } finally {
                conn.disconnect()
            }
        }

    /**
     * Turns the NWS response into time spans.
     *
     * Times used, checked against live NWS data:
     *  - start: `onset` (when the hazard begins), else `effective`
     *  - end:   `ends` (when the hazard ends). About 1 alert in 11 has none, e.g. a
     *    flood warning "until further notice"; those get end = null.
     *  `expires` is NOT used: it's when the message expires, which can be hours
     *  before the hazard even starts. NWS drops an alert from the active list
     *  once it's no longer in effect, so open-ended alerts disappear on the next update.
     */
    internal fun parse(body: String, nowSec: Long): List<WeatherAlert> {
        val features = JSONObject(body).optJSONArray("features") ?: return emptyList()
        val out = mutableListOf<WeatherAlert>()
        for (i in 0 until features.length()) {
            val p = features.optJSONObject(i)?.optJSONObject("properties") ?: continue
            if (p.optString("status") != "Actual") continue        // skip tests and exercises
            if (p.optString("messageType") == "Cancel") continue

            val start = time(p, "onset") ?: time(p, "effective") ?: nowSec
            val end = time(p, "ends")
            if (end != null && end <= nowSec) continue              // already over

            out += WeatherAlert(
                event = p.optString("event").ifBlank { "Weather alert" },
                severity = p.optString("severity").ifBlank { "Unknown" },
                start = start,
                end = end,
            )
        }
        // The same alert can come back once per forecast zone; keep one of each
        return out.distinctBy { Triple(it.event, it.start, it.end) }.sortedBy { it.start }
    }

    private fun time(o: JSONObject, key: String): Long? {
        if (o.isNull(key)) return null
        return try {
            OffsetDateTime.parse(o.getString(key)).toEpochSecond()
        } catch (e: DateTimeParseException) {
            null
        }
    }
}
