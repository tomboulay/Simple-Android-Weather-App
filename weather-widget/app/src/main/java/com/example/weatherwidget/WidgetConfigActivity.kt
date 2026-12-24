package com.example.weatherwidget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Background settings for the widget.
 *
 * Opened from the widget's long-press menu. It's optional, so Android skips it when the
 * widget is added.
 */
class WidgetConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()   // status bar icons follow light/dark mode; Scaffold handles the insets
        super.onCreate(savedInstanceState)

        val appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val resultIntent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

        // If the user backs out, the launcher treats it as cancelled
        setResult(RESULT_CANCELED, resultIntent)

        lifecycleScope.launch {
            val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            val prefs = getAppWidgetState(
                this@WidgetConfigActivity, PreferencesGlanceStateDefinition, glanceId
            )
            val initial = WidgetStyle.from(prefs)
            val forecast = Forecast.from(prefs)

            setContent {
                AppTheme {
                    ConfigScreen(initial, forecast) { chosen ->
                        lifecycleScope.launch {
                            updateAppWidgetState(this@WidgetConfigActivity, glanceId) { chosen.writeTo(it) }
                            WeatherWidget().update(this@WidgetConfigActivity, glanceId)
                            setResult(RESULT_OK, resultIntent)
                            finish()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigScreen(
    initial: WidgetStyle,
    forecast: Forecast?,
    onSave: (WidgetStyle) -> Unit,
) {
    var color by rememberSaveable { mutableStateOf(initial.color) }
    var opacity by rememberSaveable { mutableFloatStateOf(initial.opacity) }
    val style = WidgetStyle(color, opacity)

    Scaffold(topBar = { TopAppBar(title = { Text("Widget background") }) }) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            WidgetPreview(style, forecast)

            Text("Background", style = MaterialTheme.typography.titleSmall)
            Column(Modifier.selectableGroup()) {
                BgColor.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = color == option,
                                onClick = { color = option },
                                role = Role.RadioButton
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = color == option, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(option.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                option.hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (color != BgColor.SYSTEM) {
                Text(
                    "Opacity: ${(opacity * 100).roundToInt()}%",
                    style = MaterialTheme.typography.titleSmall
                )
                Slider(
                    value = opacity,
                    onValueChange = { opacity = it },
                    valueRange = 0f..1f,
                    steps = 19            // 5% steps
                )
            }

            Button(onClick = { onSave(style) }, modifier = Modifier.fillMaxWidth()) {
                Text("Save")
            }

            val context = LocalContext.current
            TextButton(
                onClick = { context.startActivity(Intent(context, SettingsActivity::class.java)) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("API keys and location")
            }
        }
    }
}

/**
 * Shows the widget over a checkerboard, so you can see how much of the wallpaper
 * will show through. "System colors" is approximated with the app's own theme.
 */
@Composable
private fun WidgetPreview(style: WidgetStyle, forecast: Forecast?) {
    val context = LocalContext.current
    val darkInk = style.darkInk(context)
    val bg = when (style.color) {
        BgColor.SYSTEM -> MaterialTheme.colorScheme.surfaceContainer
        else -> style.backgroundColor
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(170.dp)
            .clip(RoundedCornerShape(16.dp))
            .drawBehind {
                val cell = 12.dp.toPx()
                val cols = (size.width / cell).toInt() + 1
                val rows = (size.height / cell).toInt() + 1
                for (r in 0 until rows) for (c in 0 until cols) {
                    drawRect(
                        color = if ((r + c) % 2 == 0) Color(0xFFB0B0B0) else Color(0xFF6E6E6E),
                        topLeft = Offset(c * cell, r * cell),
                        size = Size(cell, cell)
                    )
                }
            }
            .background(bg)
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        val widthDp = maxWidth.value
        val heightDp = maxHeight.value
        if (forecast == null) {
            Text(
                "Preview appears once the forecast has loaded",
                color = if (darkInk) Color(0xFF3C4043) else Color(0xFFDADCE0)
            )
        } else {
            val bitmap = remember(style, darkInk, widthDp, heightDp) {
                ForecastChart.render(
                    context, widthDp, heightDp, forecast,
                    darkInk = darkInk,
                    textShadow = style.needsTextShadow,
                ).main.asImageBitmap()
            }
            Image(bitmap = bitmap, contentDescription = "Widget preview")
        }
    }
}
