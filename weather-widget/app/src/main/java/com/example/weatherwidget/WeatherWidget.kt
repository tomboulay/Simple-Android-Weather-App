package com.example.weatherwidget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.util.SizeF
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LocalAppWidgetOptions
import androidx.glance.appwidget.SizeMode
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider

class WeatherWidget : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

    // Redraw at the exact size when the user resizes the widget
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val prefs = currentState<Preferences>()
            val forecast = Forecast.from(prefs)
            val error = FetchError.from(prefs)
            val style = WidgetStyle.from(prefs)
            val size = LocalSize.current
            val ctx = LocalContext.current
            val darkInk = style.darkInk(ctx)

            GlanceTheme {
                // With system colors, the launcher switches the background between light and dark
                // by itself. The text and lines go in a separate image tinted with a theme color,
                // so they switch at the same moment.
                val liveTheme = style.color == BgColor.SYSTEM
                val background = if (liveTheme) {
                    GlanceModifier.background(GlanceTheme.colors.widgetBackground)
                } else {
                    GlanceModifier.background(ColorProvider(style.backgroundColor))
                }

                Box(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .appWidgetBackground()
                        .cornerRadius(16.dp)
                        .then(background)
                        .padding(8.dp)
                        // Tapping the widget opens the radar screen
                        .clickable(actionStartActivity<RadarActivity>()),
                    contentAlignment = Alignment.Center
                ) {
                    if (forecast == null) {
                        Text(
                            error?.describe(prefs) ?: "Loading forecast…",
                            style = TextStyle(
                                color = if (liveTheme) GlanceTheme.colors.onSurface else ColorProvider(
                                    if (darkInk) Color(0xFF3C4043) else Color(0xFFDADCE0)
                                )
                            )
                        )
                    } else {
                        val note = forecast.staleNote(error)
                        // One update carries a chart for every size the launcher may show
                        // (portrait and landscape, plus more on foldables)
                        val sizeCount = LocalAppWidgetOptions.current.getParcelableArrayList(
                            AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java
                        )?.size ?: 2
                        val chart = ForecastChart.render(
                            context,
                            size.width.value - 16f,    // minus 8dp padding on each side
                            size.height.value - 16f,
                            forecast,
                            darkInk = darkInk,
                            textShadow = style.needsTextShadow,
                            note = note,
                            separateInk = liveTheme,
                            sizeCount = sizeCount,
                        )
                        Image(
                            provider = ImageProvider(chart.main),
                            contentDescription = listOfNotNull(ForecastChart.describe(forecast), note)
                                .joinToString(". "),
                            modifier = GlanceModifier.fillMaxSize()
                        )
                        chart.ink?.let { ink ->
                            Image(
                                provider = ImageProvider(ink),
                                contentDescription = null,
                                modifier = GlanceModifier.fillMaxSize(),
                                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurface)
                            )
                        }
                    }
                }
            }
        }
    }
}

class WeatherWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = WeatherWidget()

    /**
     * Android calls this whenever a widget is added (not just the first), after the app is
     * updated, and after a restart. So every new widget gets data right away, and a changed
     * interval, location or API key takes effect as soon as a new APK is installed.
     */
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        WeatherWorker.schedule(context)
        WeatherWorker.refreshNow(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WeatherWorker.cancel(context)
    }
}
