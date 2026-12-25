# Weather widget

A home-screen widget for **Android 17 or newer** (API 37) with a 3-day forecast chart: a temperature line (left axis),
precipitation bars (right axis, inches per hour; rain blue, snow pink), a "Now" line with the current
temperature, sunrise/sunset lines with their times, and each day's high and low.
Active National Weather Service alerts (US only) show as red blocks behind the chart.
Tapping it opens a radar map of the area, with current warnings and watches across the top.

Data comes from OpenWeather **One Call API 4.0** (needs that subscription), plus
OpenWeather's free 5 day / 3 hour forecast for the last day. Alerts come from the US National
Weather Service (NWS), which is free and needs no key.

## What it looks like

**Home-screen widget**, with the White and Dark backgrounds:

![Two widgets, white and dark, each with a temperature line, rain and snow bars, sunrise and sunset times, and daily highs and lows](docs/widget.png)

**Radar screen**, showing current radar (left) and the forecast (right):

<img src="docs/radar-now.png" width="300" alt="Radar screen: map of the Boston area with light rain in blue"> <img src="docs/radar-forecast.png" width="300" alt="Radar screen: forecast of rain moving in from the west">

These are browser renderings, not phone screenshots, so details such as fonts can differ. The widget
shows made-up weather. The radar shows real data for the app's default location, with a CARTO key
set for the map behind it. They were made before weather alerts were added, so they don't show any.

## Install and set up

1. Build the app from the source code (see [Build](#build)); this repository doesn't provide an APK.
   Copy the APK you built to the phone, open it, and allow the install when asked.
2. Open the **Weather Widget** app and fill in the settings:
   - **OpenWeather API key** (required), from https://home.openweathermap.org/api_keys.
     Its account needs the One Call API 4.0 subscription, which asks for a payment card.
     See [API usage](#api-usage).
   - **CARTO basemaps key** (optional, free for personal use), from
     https://carto.com/basemaps/apikey. It shows the map behind the radar. If you restrict
     the key to certain hosts, allow `appassets.local`, the address the radar page uses.
   - **Location** (optional), as `latitude, longitude`. If you leave it empty, the app uses MIT
     in Cambridge, Massachusetts.
3. Long-press the home screen → **Widgets** → **Weather Widget**.

To change the settings later, tap the widget and then **Settings**.

## Privacy

The keys and location are kept in the app's private storage on the phone and left out of
backups. The app has no server, ads or analytics. It sends your OpenWeather key and location
to OpenWeather, and the location to the US National Weather Service for alerts. The radar screen
also asks RainViewer, Iowa State University (radar forecast), CARTO and OpenWeather for map tiles
of the area shown. Only CARTO and OpenWeather get a key: their own.

## Build

- **Android Studio:** open the `weather-widget` folder and run the app.
- **Command line:** in `weather-widget`, run `./gradlew assembleDebug`. It needs the Android SDK
  and JDK 17 or newer.
- **On a RunPod pod, without installing the SDK on your computer:** use `build_apk.sh`; see
  [RUNPOD.md](RUNPOD.md).

It builds with Gradle 9.9.4 (through the wrapper), Android Gradle Plugin 9.5.3 and Kotlin 2.5.0.
Library versions are in `weather-widget/app/build.gradle.kts`.

APKs contain no API keys unless you build with `--embed-keys` (or the Gradle property
`embedKeys=true`). Never share an APK built that way.

## Files

The app is in `weather-widget/`, with its code in `app/src/main/java/com/example/weatherwidget/`.

| File | What it does |
| --- | --- |
| `build.gradle.kts`, `app/build.gradle.kts` | Build settings and library versions |
| `Config.kt` | Update interval (60 minutes) |
| `AppSettings.kt` | API keys and location: saving, loading and checking |
| `SettingsActivity.kt` | Screen for entering the API keys and location |
| `OpenWeatherClient.kt` | One Call 4.0 hourly and daily timelines, plus the 3-hour forecast |
| `AlertsClient.kt` | Active National Weather Service alerts for the location |
| `RadarAlerts.kt` | Picks the warnings and watches for the radar screen's banner |
| `Forecast.kt` | Data model and saving to widget state |
| `WeatherWorker.kt` | Hourly fetch and redraw with WorkManager |
| `ApiUsage.kt` | Counts each day's requests per service, shown at the bottom of Settings |
| `ForecastChart.kt` | Draws the chart onto a bitmap |
| `WeatherWidget.kt` | The Glance widget and its receiver; tap opens the radar |
| `WidgetStyle.kt` | Background settings: color (system, white, dark) and opacity |
| `WidgetConfigActivity.kt` | Widget background screen with a live preview |
| `RadarActivity.kt` + `assets/radar.html` | Leaflet map with the radar and precipitation layers (Leaflet 1.9.4 is bundled in `assets/leaflet`) |

## Where each part of the chart comes from

| Part of the chart | Source | Step |
| --- | --- | --- |
| Past 6 hours | One Call 4.0 `timeline/1h` (history) | 1 hour |
| Next 48 hours | One Call 4.0 `timeline/1h` (forecast) | 1 hour |
| Hours 48-72 | `data/2.5/forecast` (5 day / 3 hour) | 3 hours |
| Sunrise / sunset, daily high / low | One Call 4.0 `timeline/1day` | daily |
| Red alert blocks | NWS `api.weather.gov/alerts/active` (free, no key) | hourly |

One Call 4.0's hourly forecast stops at 48 hours, which is why the last day uses
the 3-hour forecast. Its precipitation bars are wider.

## API usage

The hourly timeline returns up to 20 records per call, and each page is billed as a
call. Each hourly run makes about 6 calls (4 hourly pages, 1 daily, 1 three-hour),
so about 144 calls a day, well within the 1,000 free calls a day.

Alerts add one free NWS call per hourly run, plus one each time the radar screen is shown and every
10 minutes while it stays open.

The bottom of the settings screen shows today's calls to each service. The counts are kept on the
phone and reset at midnight in its time zone, so they can differ from the provider's own totals.

## Weather alerts

- **Widget:** a red block runs from each alert's start to its end, with its name if there's room.
  Warnings are darkest, watches lighter, and advisories and statements lightest. An alert with
  no end time runs to the right edge and its name ends with "→".
- **Radar screen:** a banner lists the warnings (red) and watches (amber) in effect right now. It
  updates when the screen opens and every 10 minutes, and uses the widget's saved alerts when offline.
- **Don't rely on it for urgent warnings:** the widget updates every 60 minutes, so a short warning,
  such as for a tornado, can show up late or not at all. Keep the phone's emergency alerts on.
- **Coverage:** the US only. Elsewhere, no alerts are shown.
- **If you publish your own version:** NWS asks apps to identify themselves with a way to contact
  the developer. Set it in `Config.NWS_USER_AGENT`.
- **Tests:** `./gradlew testDebugUnitTest` checks how alerts are read and which ones the banner shows.

## Background settings

Each widget has its own background: **System colors** (solid, follows Material You
and light/dark mode), **White** or **Dark**, with an opacity slider for White and Dark.
White uses dark text and lines and Dark uses light ones, so at low opacity pick
the one that suits your wallpaper. Below 50% opacity, labels get a soft outline.

The settings screen is skipped when you add the widget. To open it, long-press the widget
and choose the settings (pencil) option. The name of that option depends on your launcher.

## Notes

- **Precipitation colors:** rain is blue and snow is pink, stacked when both fall in
  the same period. Snow is shown as its liquid-water amount, not snow depth.
- **Precipitation axis:** values are rates in inches per hour, so the hourly and
  3-hour data share one scale. A 3-hour total is shown as its average rate.
- **Unconfirmed API details:** the One Call 4.0 docs don't say whether the `next`
  URLs include `units` and `appid`; the client adds them if they're missing. They
  also don't say whether `rain.1h` is a rate or an hourly total; at a 1-hour step
  the two are the same number.
- **Radar layers:** switch between them at the top right of the map; the app remembers your choice.
  - **Radar** (default) is real radar from [RainViewer](https://www.rainviewer.com/), with rain in
    blue and snow in pink. It needs no key, but only covers places with radar, and gets blocky when
    you zoom in, because RainViewer stops at zoom level 7. Radar measures signal strength, so the
    legend runs from light to heavy instead of giving amounts.
  - **Time slider and forecast** (Radar layer): goes from 2 hours ago to about 16 hours ahead. Past
    times are real radar. Future times, marked "Forecast" on a dark label, are what the US weather
    service's HRRR model expects radar to show, hour by hour, from
    [Iowa State University](https://mesonet.agron.iastate.edu/GIS/model.phtml). It's a computer
    forecast: places and times can be off, and it often doesn't line up exactly with the radar at
    "Now". It also marks freezing rain and sleet as ice. It only covers the US without Alaska and
    Hawaii; for locations elsewhere, the slider stops at now.
  - **OpenWeather model** is the free `precipitation_new` layer from Weather Maps 1.0. It covers the
    whole world, but shows rain and snow together. Its legend uses OpenWeather's published
    ["Classic rain" scale](https://openweathermap.org/map_legend), which gives amounts in mm but not
    the time period they cover.
- **RainViewer's terms:** its [free API](https://www.rainviewer.com/api.html) is for personal and
  educational use, needs a credit with a link (shown on the map), and comes with no guarantee.
  Check with RainViewer before using it in anything else.
- **Updates:** Android calls for an update when any widget is added, the app is updated or the
  phone restarts, and the widget refreshes hourly in between. "Now" moves at each redraw,
  also when offline, so it can be up to about an hour behind (longer if Android delays
  background work to save battery).
- **Radar map says "API KEY REQUIRED":** the CARTO key is wrong. The forecast isn't affected.
- **Problems:** a missing or rejected API key is named on the widget. If the data is more
  than 90 minutes old, "Updated 2h ago" appears above the chart. Failures are logged
  under `WeatherWorker` in Logcat.
- **Testing:** in Android Studio, App Inspection → Background Task Inspector
  lets you run the worker without waiting an hour.

## Credits

Weather data by [OpenWeather](https://openweathermap.org/). Radar by [RainViewer](https://www.rainviewer.com/).
Radar forecast from NOAA's HRRR model, by the [Iowa Environmental Mesonet](https://mesonet.agron.iastate.edu/)
of Iowa State University. Alerts by the [National Weather Service](https://www.weather.gov/). Map © [OpenStreetMap](https://www.openstreetmap.org/copyright)
contributors, © [CARTO](https://carto.com/attributions). The radar page uses
[Leaflet](https://leafletjs.com/), under the BSD 2-Clause license in
`weather-widget/app/src/main/assets/leaflet/LICENSE`.

## License

The code is under the [MIT License](LICENSE), except for the bundled copy of Leaflet, which has its own
license (see Credits). The weather, radar and map services have their own terms, which apply to anyone
using the app or building on it. The map images in this README include material from OpenStreetMap and
CARTO, which the MIT License doesn't cover.
