package com.example.weatherwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

/**
 * Checks the NWS parser against real alerts from api.weather.gov
 * (saved December 25, 2026, trimmed to the fields that matter, plus a few edited copies).
 * Run with: ./gradlew testDebugUnitTest
 */
class AlertsClientTest {

    private fun resource(name: String) =
        javaClass.classLoader!!.getResource(name)!!.readText()

    private fun epoch(iso: String) = OffsetDateTime.parse(iso).toEpochSecond()

    // Christmas morning, before every alert in the sample ends
    private val now = epoch("2026-12-25T10:30:00-05:00")

    @Test
    fun noAlerts() {
        assertTrue(AlertsClient.parse(resource("nws_alerts_empty.json"), now).isEmpty())
    }

    @Test
    fun parsesRealAlerts() {
        val alerts = AlertsClient.parse(resource("nws_alerts_sample.json"), now)

        // 7 entries in: a duplicate (same alert, other zone), a Test message,
        // an NWS test with no times, and a Cancel are dropped -> 3 left
        assertEquals(alerts.toString(), 3, alerts.size)
        assertTrue(alerts.none { it.event.contains("Test") })
        assertTrue(alerts.none { it.event == "Small Craft Advisory" })   // the cancelled one
    }

    @Test
    fun usesOnsetAndEnds() {
        val alerts = AlertsClient.parse(resource("nws_alerts_sample.json"), now)
        val ended = alerts.first { it.end != null && it.event == "Flood Warning" }
        assertEquals(epoch("2026-12-25T10:19:00-05:00"), ended.start)
        assertEquals(epoch("2026-12-26T13:00:00-05:00"), ended.end)
        assertEquals(WeatherAlert.Level.WARNING, ended.level)
    }

    @Test
    fun noEndTimeMeansUntilFurtherNotice() {
        val alerts = AlertsClient.parse(resource("nws_alerts_sample.json"), now)
        val open = alerts.first { it.end == null }
        assertEquals("Flood Warning", open.event)
        assertNull(open.end)
    }

    @Test
    fun fallsBackToEffectiveWhenNoOnset() {
        val alerts = AlertsClient.parse(resource("nws_alerts_sample.json"), now)
        val adv = alerts.first { it.event == "Winter Weather Advisory" }
        assertEquals(epoch("2026-12-25T08:00:00-05:00"), adv.start)
        assertEquals(WeatherAlert.Level.ADVISORY, adv.level)
    }

    @Test
    fun dropsAlertsThatHaveEnded() {
        val later = epoch("2026-12-26T00:00:00-05:00")   // after the advisory's 11 PM end
        val alerts = AlertsClient.parse(resource("nws_alerts_sample.json"), later)
        assertTrue(alerts.none { it.event == "Winter Weather Advisory" })
        assertEquals(2, alerts.size)
    }
}
