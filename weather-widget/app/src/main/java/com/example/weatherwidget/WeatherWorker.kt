package com.example.weatherwidget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Fetches the forecast and redraws every widget. Runs every 60 minutes.
 *
 * The hourly run doesn't wait for a network connection, so the "Now" line keeps moving
 * while the phone is offline. If its fetch fails, it queues a one-off run that does wait
 * for a connection.
 *
 * OpenWeather calls per run: about 4 for the hourly timeline (20 hours per call),
 * 1 for the daily data (sunrise, sunset, low, high) and 1 for the 3-hour forecast. That's about 144 a day.
 * Plus 1 call to the National Weather Service for alerts (free, no key).
 */
class WeatherWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val now = System.currentTimeMillis() / 1000
        val hourStart = now - now % HOUR
        val windowStart = hourStart - Forecast.PAST_HOURS * HOUR
        val windowEnd = now + Forecast.AHEAD_HOURS * HOUR

        // 1. Hourly: past 6 hours + next 48 hours. Required.
        val settings = AppSettings.load(applicationContext)
        if (settings.owmKey.isBlank()) return failed(FetchError.NO_KEY)
        val client = OpenWeatherClient(settings.owmKey, settings.place) { url ->
            ApiUsage.count(applicationContext, url)
        }

        // Alerts don't depend on OpenWeather, so they're saved even if the forecast fails.
        // Optional; without new ones, the last ones are kept until they end.
        val alerts = safely {
            AlertsClient.fetch(settings.place, now) { url -> ApiUsage.count(applicationContext, url) }
        }
        GlanceAppWidgetManager(applicationContext)
            .getGlanceIds(WeatherWidget::class.java)
            .forEach { id ->
                updateAppWidgetState(applicationContext, id) { prefs ->
                    val current = (alerts ?: Forecast.readAlerts(prefs)).filter { it.end == null || it.end > now }
                    Forecast.writeAlerts(prefs, current)
                }
            }

        val hourly = try {
            client.hourly(windowStart - HOUR, now + 48 * HOUR)
        } catch (e: OpenWeatherClient.HttpException) {
            logFailure(e)
            return if (e.code == 401) failed(FetchError.BAD_KEY) else failed(FetchError.OTHER, reason(e))
        } catch (e: IOException) {
            logFailure(e)
            return failed(FetchError.OTHER, reason(e))
        } catch (e: JSONException) {
            logFailure(e)
            return failed(FetchError.OTHER, reason(e))
        }
        if (hourly.isEmpty()) return failed(FetchError.OTHER, "no data returned")
        val lastHourlyEnd = hourly.last().periodEnd

        // 2. 3-hour forecast for what's beyond the hourly data (hours ~48-72). Optional.
        val tail = safely { client.threeHourly() }.orEmpty()
            .filter { it.periodEnd > lastHourlyEnd && it.periodStart <= windowEnd }
            .map { it.copy(periodStart = maxOf(it.periodStart, lastHourlyEnd)) }

        // 3. Sunrise / sunset and low / high for every day the chart covers. Optional; falls back to the last values.
        val zone = ZoneId.systemDefault()
        val firstMidnight = Instant.ofEpochSecond(windowStart).atZone(zone)
            .toLocalDate().atStartOfDay(zone).toEpochSecond()
        val daily = safely { client.daily(firstMidnight - 12 * HOUR, days = 6) }

        GlanceAppWidgetManager(applicationContext)
            .getGlanceIds(WeatherWidget::class.java)
            .forEach { id ->
                updateAppWidgetState(applicationContext, id) { prefs ->
                    val old = Forecast.from(prefs)
                    Forecast(
                        points = hourly + tail,
                        sunEvents = daily?.sunEvents ?: old?.sunEvents.orEmpty(),
                        dayTemps = daily?.dayTemps ?: old?.dayTemps.orEmpty(),
                        fetchedAt = now,
                    ).writeTo(prefs)
                    FetchError.clear(prefs)
                }
            }
        WeatherWidget().updateAll(applicationContext)
        return Result.success()
    }

    /** Saves the reason, redraws with the data we have, and arranges another try if that could help. */
    private suspend fun failed(error: FetchError, detail: String? = null): Result {
        GlanceAppWidgetManager(applicationContext)
            .getGlanceIds(WeatherWidget::class.java)
            .forEach { id ->
                updateAppWidgetState(applicationContext, id) { prefs -> error.writeTo(prefs, detail) }
            }
        WeatherWidget().updateAll(applicationContext)

        return when {
            // Trying again soon won't fix a settings problem; saving the settings fetches again
            error != FetchError.OTHER -> Result.failure()
            PERIODIC in tags -> {
                enqueueFetch(applicationContext, ExistingWorkPolicy.KEEP)
                Result.success()
            }
            runAttemptCount < 3 -> Result.retry()
            else -> Result.failure()
        }
    }

    private inline fun <T> safely(block: () -> T): T? = try {
        block()
    } catch (e: IOException) {
        logFailure(e)
        null
    } catch (e: JSONException) {
        logFailure(e)
        null
    }

    /** A short reason for the widget. Never uses the exception's message, which can contain the URL and API key. */
    private fun reason(e: Exception): String = when (e) {
        is OpenWeatherClient.HttpException -> "HTTP ${e.code}"
        is UnknownHostException, is ConnectException -> "no connection"
        is SocketTimeoutException -> "timed out"
        is JSONException -> "unexpected reply"
        else -> e.javaClass.simpleName
    }

    /** Logs only the type for most errors, because their messages can contain the URL and API key. */
    private fun logFailure(e: Exception) {
        val detail = (e as? OpenWeatherClient.HttpException)?.message ?: e.javaClass.simpleName
        Log.w(TAG, "Fetch failed: $detail")
    }

    companion object {
        private const val TAG = "WeatherWorker"
        private const val HOUR = 3600L
        private const val PERIODIC = "weather_hourly"
        private const val ONE_OFF = "weather_now"

        private val network = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        /**
         * Hourly updates. UPDATE applies a changed interval to an existing schedule without
         * restarting its clock. The first run is one interval away; [refreshNow] covers the
         * time until then, so adding a widget doesn't fetch twice.
         */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<WeatherWorker>(
                Config.UPDATE_INTERVAL_MINUTES, TimeUnit.MINUTES
            )
                .setInitialDelay(Config.UPDATE_INTERVAL_MINUTES, TimeUnit.MINUTES)
                .addTag(PERIODIC)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request
            )
        }

        /** Fetch right away, e.g. when a widget is added or the app is updated. */
        fun refreshNow(context: Context) = enqueueFetch(context, ExistingWorkPolicy.REPLACE)

        /**
         * Uses newly saved settings right away. Drops the saved forecast if it's for another
         * place, and the last error, which the new settings may have fixed.
         */
        suspend fun settingsChanged(context: Context, newLocation: Boolean) {
            GlanceAppWidgetManager(context).getGlanceIds(WeatherWidget::class.java).forEach { id ->
                updateAppWidgetState(context, id) { prefs ->
                    FetchError.clear(prefs)
                    if (newLocation) Forecast.clear(prefs)
                }
            }
            WeatherWidget().updateAll(context)
            refreshNow(context)
        }

        private fun enqueueFetch(context: Context, policy: ExistingWorkPolicy) {
            val request = OneTimeWorkRequestBuilder<WeatherWorker>()
                .setConstraints(network)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_OFF, policy, request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(PERIODIC)
                cancelUniqueWork(ONE_OFF)
                cancelUniqueWork("redraw")   // the 15-minute redraw worker from an earlier version
            }
        }
    }
}
