package com.example.weatherwidget

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/**
 * Full-screen map of the area with RainViewer's radar, or OpenWeather's precipitation layer, on top,
 * and a banner above it for National Weather Service warnings and watches in effect right now.
 * Opened when the user taps the widget or the app's icon. Until the app is set up,
 * it opens the settings screen instead.
 *
 * The map itself is a small Leaflet page in assets/radar.html; this activity
 * fills in Leaflet (from assets/leaflet), the location and API keys, and shows it in a WebView.
 */
class RadarActivity : ComponentActivity() {

    private lateinit var webView: WebView

    /** The settings the page was last loaded with, to reload it after they change. */
    private var shown: AppSettings? = null

    /** Done once the page is ready for showAlerts(). Replaced each time the page is loaded. */
    private var pageLoaded = CompletableDeferred<Unit>()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        // The page is always light, so the status and navigation bars need dark icons
        val bars = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        super.onCreate(savedInstanceState)

        if (!AppSettings.load(this).isComplete) {
            openSettings()
            finish()
            return
        }

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    pageLoaded.complete(Unit)
                }

                // Only counts the page's requests (on a background thread); null loads them as usual
                override fun shouldInterceptRequest(
                    view: WebView, request: WebResourceRequest
                ): WebResourceResponse? {
                    ApiUsage.count(applicationContext, request.url)
                    return null
                }

                // Links (the map credits) open in the browser, so the map stays put
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, request.url))
                    } catch (e: ActivityNotFoundException) {
                        // No browser on this phone: nothing to open
                    }
                    return true
                }
            }
        }
        val settingsButton = Button(this).apply {
            text = "Settings"
            setOnClickListener { openSettings() }
        }

        // Apps draw behind the system bars. Padding on the container keeps the
        // map's buttons and labels clear of them (a WebView ignores its own padding).
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(webView)
            addView(
                settingsButton,
                FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.LEFT).apply {
                    // Above the page's time slider and the map credits, which can take two lines
                    bottomMargin = (96 * resources.displayMetrics.density).toInt()
                }
            )
        }
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(container)

        // Alerts: each time the screen is shown, then every 10 minutes while it's visible
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    showAlerts()
                    delay(ALERT_REFRESH_MS)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val current = AppSettings.load(this)
        if (current == shown) return
        shown = current

        val html = asset("radar.html")
            .replace("/*__LEAFLET_CSS__*/", asset("leaflet/leaflet.css"))
            .replace("/*__LEAFLET_JS__*/", asset("leaflet/leaflet.js"))
            .replace("__LAT__", current.place.latText)
            .replace("__LON__", current.place.lonText)
            // quote() makes a safe JavaScript string out of whatever was typed
            .replace("__OWM_KEY__", JSONObject.quote(current.owmKey))
            .replace("__CARTO_KEY__", JSONObject.quote(current.cartoKey))

        pageLoaded = CompletableDeferred()
        webView.loadDataWithBaseURL(
            "https://appassets.local/", html, "text/html", "utf-8", null
        )
    }

    private suspend fun showAlerts() {
        val now = System.currentTimeMillis() / 1000
        val alerts = try {
            AlertsClient.fetch(AppSettings.load(this).place, now) { url -> ApiUsage.count(applicationContext, url) }
        } catch (e: IOException) {
            savedAlerts()        // offline: use what the widget saved at its last update
        } catch (e: JSONException) {
            savedAlerts()
        }
        val json = RadarAlerts.toJson(RadarAlerts.current(alerts, now), now)
        pageLoaded.await()
        webView.evaluateJavascript("showAlerts($json)", null)
    }

    /** The alerts the widget saved at its last hourly update. */
    private suspend fun savedAlerts(): List<WeatherAlert> {
        val id = GlanceAppWidgetManager(this).getGlanceIds(WeatherWidget::class.java).firstOrNull()
            ?: return emptyList()
        return Forecast.readAlerts(getAppWidgetState(this, PreferencesGlanceStateDefinition, id))
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    private fun asset(path: String) = assets.open(path).bufferedReader().use { it.readText() }

    // Stop the page's timers while it's not on screen, so it doesn't keep fetching tiles.
    // pauseTimers() affects every WebView in the app; this is the only one.
    override fun onPause() {
        webView.onPause()
        webView.pauseTimers()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.resumeTimers()
        webView.onResume()
    }

    override fun onDestroy() {
        // Not created if the settings screen was opened instead
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    private companion object {
        const val ALERT_REFRESH_MS = 10 * 60 * 1000L
    }
}
