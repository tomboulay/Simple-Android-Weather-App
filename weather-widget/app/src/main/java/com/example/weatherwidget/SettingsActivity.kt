package com.example.weatherwidget

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Where the API keys and location are entered. Opens by itself until the app is set up;
 * after that, from the radar screen or a widget's background settings.
 */
class SettingsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val saved = AppSettings.load(this)
        setContent {
            AppTheme {
                SettingsScreen(saved) { new ->
                    lifecycleScope.launch {
                        new.save(applicationContext)
                        WeatherWorker.settingsChanged(
                            applicationContext, newLocation = new.place != saved.place
                        )
                        finish()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(saved: AppSettings, onSave: (AppSettings) -> Unit) {
    var owmKey by rememberSaveable { mutableStateOf(saved.owmKey) }
    var cartoKey by rememberSaveable { mutableStateOf(saved.cartoKey) }
    var location by rememberSaveable { mutableStateOf(saved.location?.toString().orEmpty()) }

    val parsedLocation = Location.parse(location)
    // Empty means the default; a typing mistake shouldn't silently become the default
    val locationOk = location.isBlank() || parsedLocation != null
    val ready = owmKey.isNotBlank() && locationOk

    Scaffold(topBar = { TopAppBar(title = { Text("Weather Widget settings") }) }) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            KeyField(
                label = "OpenWeather API key",
                hint = "Required. Its account needs the One Call API 4.0 subscription. " +
                    "A new key can take a few hours to start working.",
                url = "https://home.openweathermap.org/api_keys",
                value = owmKey,
                onChange = { owmKey = it }
            )
            KeyField(
                label = "CARTO basemaps key",
                hint = "Optional. Shows the map behind the radar.",
                url = "https://carto.com/basemaps/apikey",
                value = cartoKey,
                onChange = { cartoKey = it }
            )
            OutlinedTextField(
                value = location,
                onValueChange = { location = it },
                label = { Text("Location (latitude, longitude)") },
                placeholder = { Text(Location.DEFAULT.toString()) },
                supportingText = {
                    Text(
                        "Leave empty to use MIT (Cambridge, Massachusetts). In Google Maps, press " +
                            "and hold a spot to see its coordinates."
                    )
                },
                isError = !locationOk,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { onSave(AppSettings(owmKey, cartoKey, parsedLocation)) },
                enabled = ready,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save")
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            ApiUsageList()
        }
    }
}

/** Today's requests to each service. Checked every few seconds, so it also resets at midnight while open. */
@Composable
private fun ApiUsageList() {
    val context = LocalContext.current
    val counts by produceState(ApiUsage.today(context)) {
        while (true) {
            delay(3_000)
            value = ApiUsage.today(context)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("API calls today", style = MaterialTheme.typography.titleMedium)
        counts.forEach { (api, count) ->
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(api.label, modifier = Modifier.weight(1f))
                Text("%,d".format(count))
            }
        }
        Text(
            "Resets at midnight. Map and radar counts include every map tile, and may include " +
                "some loaded from the phone's cache.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun KeyField(
    label: String,
    hint: String,
    url: String,
    value: String,
    onChange: (String) -> Unit,
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    val browser = LocalUriHandler.current

    Column {
        OutlinedTextField(
            value = value,
            // Keys never contain spaces, but pasting often adds one
            onValueChange = { text -> onChange(text.filterNot { it.isWhitespace() }) },
            label = { Text(label) },
            supportingText = { Text(hint) },
            singleLine = true,
            visualTransformation =
                if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password, autoCorrectEnabled = false
            ),
            trailingIcon = {
                TextButton(onClick = { visible = !visible }) { Text(if (visible) "Hide" else "Show") }
            },
            modifier = Modifier.fillMaxWidth()
        )
        TextButton(onClick = { browser.openUri(url) }) { Text("Get a key") }
    }
}
