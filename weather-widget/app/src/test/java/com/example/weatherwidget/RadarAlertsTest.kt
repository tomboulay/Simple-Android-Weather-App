package com.example.weatherwidget

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale

class RadarAlertsTest {

    private fun epoch(iso: String) = OffsetDateTime.parse(iso).toEpochSecond()
    private val zone = ZoneId.of("America/New_York")
    private val now = epoch("2026-12-25T10:30:00-05:00")   // Friday

    private fun alert(event: String, start: String, end: String?) =
        WeatherAlert(event, "Severe", epoch(start), end?.let { epoch(it) })

    private val sample = listOf(
        alert("Winter Storm Watch", "2026-12-25T06:00:00-05:00", "2026-12-26T19:00:00-05:00"),
        alert("Flood Warning", "2026-12-25T09:00:00-05:00", null),
        alert("Wind Advisory", "2026-12-25T08:00:00-05:00", "2026-12-25T18:00:00-05:00"),
        alert("Winter Storm Warning", "2026-12-26T13:00:00-05:00", "2026-12-27T07:00:00-05:00"),
        alert("Blizzard Warning", "2026-12-25T07:00:00-05:00", "2026-12-25T10:00:00-05:00"),
        alert("Tornado Warning", "2026-12-25T10:15:00-05:00", "2026-12-25T11:00:00-05:00"),
    )

    @Test
    fun keepsOnlyWarningsAndWatchesInEffectNow() {
        val current = RadarAlerts.current(sample, now).map { it.event }
        // Advisory: not a warning or watch. Winter Storm Warning: starts tomorrow.
        // Blizzard Warning: ended at 10:00.
        // Order: warnings first, soonest-ending first; open-ended last among them.
        assertEquals(listOf("Tornado Warning", "Flood Warning", "Winter Storm Watch"), current)
    }

    @Test
    fun formatsUntilTimes() {
        val json = JSONArray(RadarAlerts.toJson(RadarAlerts.current(sample, now), now, zone, Locale.US))
        assertEquals("until 11:00 AM", json.getJSONObject(0).getString("until"))       // today: time only
        assertEquals("warning", json.getJSONObject(0).getString("level"))
        assertEquals("until further notice", json.getJSONObject(1).getString("until"))
        assertEquals("until Sat 7:00 PM", json.getJSONObject(2).getString("until"))    // another day
        assertEquals("watch", json.getJSONObject(2).getString("level"))
    }

    @Test
    fun emptyWhenNothingActive() {
        assertEquals("[]", RadarAlerts.toJson(RadarAlerts.current(emptyList(), now), now, zone, Locale.US))
    }
}
