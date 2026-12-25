package com.example.weatherwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.text.format.DateFormat
import android.view.WindowManager
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Draws the widget chart onto a bitmap:
 *  - temperature line (left axis, °F)
 *  - precipitation bars (right axis, inches per hour): rain in blue, snow in pink,
 *    stacked when both fall in the same period. Hourly data for the first
 *    48 hours gives narrow bars; the 3-hour data after that gives wider ones.
 *  - dashed "Now" line, labeled with the current temperature
 *  - sunrise (gold) and sunset (violet) lines, marked with ▲ / ▼ and the time above the plot
 *  - day names along the x-axis with each day's high / low below, and divider lines at midnight
 *  - red blocks behind everything for active National Weather Service alerts,
 *    spanning each alert's time, with its name at the top
 *
 * The x-axis is a fixed time window: PAST_HOURS before now to AHEAD_HOURS after,
 * so the "Now" line always sits in the same place and the data scrolls past it.
 */
object ForecastChart {

    private val TEMP_COLOR = Color.parseColor("#E8710A")
    private val RAIN_COLOR = Color.parseColor("#1A73E8")   // blue
    private val SNOW_COLOR = Color.parseColor("#E52592")   // pink, as on most radar maps
    private val SUNRISE_COLOR = Color.parseColor("#F9AB00")
    private val SUNSET_COLOR = Color.parseColor("#7B61FF")
    private val ALERT_COLOR = Color.parseColor("#D93025")

    private const val HOUR = 3600L

    /** Most bitmap memory one widget update may use, in full screens. Android's limit is 1.5. */
    private const val MAX_SCREENFULS = 0.85f

    /** Smallest top of the precipitation axis, so drizzle doesn't fill the chart. */
    private const val MIN_PRECIP_SCALE = 0.04f   // in/h

    /** The chart. [ink] holds the neutral text and lines when they were asked for separately. */
    class Rendered(val main: Bitmap, val ink: Bitmap?)

    fun render(
        context: Context,
        widthDp: Float,
        heightDp: Float,
        forecast: Forecast,
        /** Dark text and lines (for light backgrounds) or light ones (for dark backgrounds). */
        darkInk: Boolean,
        /** Soft outline around text, for see-through backgrounds. */
        textShadow: Boolean = false,
        /** Short warning shown above the chart, e.g. that the data is old. */
        note: String? = null,
        /** Put everything drawn in the ink color on its own bitmap, so it can be tinted. */
        separateInk: Boolean = false,
        /** How many sizes are drawn for one widget update; they share the memory limit. */
        sizeCount: Int = 1,
        nowSec: Long = System.currentTimeMillis() / 1000,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Rendered {
        // Android 17 throws if the bitmaps in one widget update total more than 1.5 screenfuls,
        // so very large widgets are drawn at a lower resolution. The limit is set at startup, and
        // a foldable may have started folded, with a smaller screen than now; MAX_SCREENFULS
        // leaves room for that.
        val density = context.resources.displayMetrics.density
        val screen = context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val bitmapCount = sizeCount.coerceAtLeast(1) * (if (separateInk) 2 else 1)
        val maxPixels = screen.width().toFloat() * screen.height() * MAX_SCREENFULS / bitmapCount
        val fullPixels = (widthDp * heightDp).coerceAtLeast(1f) * density * density
        val d = density * sqrt(maxPixels / fullPixels).coerceAtMost(1f)
        val ink = if (darkInk) Color.parseColor("#3C4043") else Color.parseColor("#DADCE0")

        val w = (widthDp * d).roundToInt().coerceAtLeast(1)
        val h = (heightDp * d).roundToInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val inkBmp = if (separateInk) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) else null
        val inkCanvas = inkBmp?.let { Canvas(it) } ?: canvas
        val result = Rendered(bmp, inkBmp)

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10 * d
            color = ink
            if (textShadow) {
                // Opposite of the ink color, so labels stay readable over any wallpaper
                val halo = if (darkInk) Color.argb(200, 255, 255, 255) else Color.argb(200, 0, 0, 0)
                setShadowLayer(2.5f * d, 0f, 0f, halo)
            }
        }

        // Warning on a line of its own at the top; the plot starts lower to make room
        if (note != null) {
            text.textAlign = Paint.Align.RIGHT
            inkCanvas.drawText(note, w - 2 * d, 10 * d, text)
        }

        // Plot area, leaving room for both y-axes, the markers on top and the day labels
        val plotL = 34 * d
        val plotR = w - 40 * d
        val plotT = (if (note != null) 32 else 20) * d
        // A second line below the day names for the high / low, unless the plot would get too short
        val dayTemps = forecast.dayTemps.associateBy { it.epochDay }
        val showDayTemps = dayTemps.isNotEmpty() && h - 29 * d - plotT >= 24 * d
        val plotB = h - (if (showDayTemps) 29 else 18) * d
        val plotW = plotR - plotL
        val plotH = plotB - plotT

        // Time window
        val t0 = nowSec - Forecast.PAST_HOURS * HOUR
        val t1 = nowSec + Forecast.AHEAD_HOURS * HOUR
        fun x(t: Long) = plotL + plotW * (t - t0).toFloat() / (t1 - t0).toFloat()

        val pts = forecast.points.filter { it.periodEnd >= t0 - 3 * HOUR && it.periodStart <= t1 + 3 * HOUR }
        if (pts.size < 2) {
            text.textAlign = Paint.Align.CENTER
            inkCanvas.drawText("Waiting for forecast…", w / 2f, h / 2f, text)
            return result
        }

        // Scales
        val inView = pts.filter { it.epoch in t0..t1 }.ifEmpty { pts }
        var tMin = floor(inView.minOf { it.tempF })
        var tMax = ceil(inView.maxOf { it.tempF })
        if (tMax - tMin < 4f) { tMin -= 2f; tMax += 2f }
        if ((tMax - tMin).toInt() % 2 != 0) tMax += 1f   // so the middle gridline is a whole degree
        val pMax = maxOf(inView.maxOf { it.precipInPerHr }, MIN_PRECIP_SCALE)

        fun yT(t: Float) = plotB - plotH * (t - tMin) / (tMax - tMin)
        fun yP(p: Float) = plotB - plotH * (p / pMax)

        // NWS alert blocks: drawn first, so every line and bar sits on top of them.
        // Warnings are the darkest red, watches lighter, advisories lightest.
        val alerts = forecast.alerts.filter { (it.end ?: Long.MAX_VALUE) > t0 && it.start < t1 }
        if (alerts.isNotEmpty()) {
            canvas.save()
            canvas.clipRect(plotL, plotT, plotR, plotB)
            val block = Paint().apply { color = ALERT_COLOR }
            val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 8.5f * d
                color = when {
                    // The launcher may switch the background between light and dark: suits both
                    separateInk -> ALERT_COLOR
                    darkInk -> Color.parseColor("#A50E0E")
                    else -> Color.parseColor("#F6AEA9")
                }
                if (textShadow) setShadowLayer(2f * d, 0f, 0f,
                    if (darkInk) Color.argb(200, 255, 255, 255) else Color.argb(200, 0, 0, 0))
            }
            // Lightest first, so a warning inside a watch stays visible
            val rowEnds = FloatArray(2) { Float.NEGATIVE_INFINITY }
            alerts.sortedByDescending { it.level.ordinal }.forEach { a ->
                val l = x(maxOf(a.start, t0))
                val r = x(minOf(a.end ?: t1, t1))   // no end time: runs to the right edge
                block.alpha = when (a.level) {
                    WeatherAlert.Level.WARNING -> 80
                    WeatherAlert.Level.WATCH -> 55
                    WeatherAlert.Level.ADVISORY -> 35
                }
                canvas.drawRect(l, plotT, r, plotB, block)

                // Name inside the block's top-left, if it fits; up to 2 rows when blocks overlap
                val text = if (a.end == null) "${a.event} →" else a.event
                val tx = l + 3 * d
                val tw = label.measureText(text)
                if (tx + tw <= r - 2 * d) {
                    val row = rowEnds.indexOfFirst { it < tx }
                    if (row >= 0) {
                        canvas.drawText(text, tx, plotT + (row + 1) * 10 * d, label)
                        rowEnds[row] = tx + tw + 4 * d
                    }
                }
            }
            canvas.restore()
        }

        // Gridlines: 3 horizontal, plus a stronger vertical line at each midnight
        val grid = Paint().apply { color = ink; alpha = 40; strokeWidth = 1 * d }
        for (k in 0..2) {
            val y = plotT + plotH * k / 2f
            inkCanvas.drawLine(plotL, y, plotR, y, grid)
        }
        val dayDivider = Paint().apply { color = ink; alpha = 120; strokeWidth = 1.25f * d }
        val days = daysCovering(t0, t1, zone)
        days.map { it.atStartOfDay(zone).toEpochSecond() }
            .filter { it in t0..t1 }
            .forEach { m -> inkCanvas.drawLine(x(m), plotT, x(m), plotB, dayDivider) }

        val sunEvents = forecast.sunEvents.filter { it.epoch in t0..t1 }

        // Everything inside the plot is clipped to it
        canvas.save()
        canvas.clipRect(plotL, plotT, plotR, plotB)

        // Precipitation bars, each spanning its own period.
        // Rain at the bottom, snow stacked on top, so a mixed hour shows both.
        val rainPaint = Paint().apply { color = RAIN_COLOR; alpha = 150 }
        val snowPaint = Paint().apply { color = SNOW_COLOR; alpha = 150 }
        pts.forEach { p ->
            if (p.precipInPerHr > 0f) {
                val l = x(p.periodStart)
                val r = x(p.periodEnd)
                val inset = (r - l) * 0.12f
                val rainTop = yP(p.rainInPerHr)
                if (p.rainInPerHr > 0f) canvas.drawRect(l + inset, rainTop, r - inset, plotB, rainPaint)
                if (p.snowInPerHr > 0f) canvas.drawRect(l + inset, yP(p.precipInPerHr), r - inset, rainTop, snowPaint)
            }
        }

        // Sunrise / sunset lines
        val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.25f * d }
        sunEvents.forEach { e ->
            sunPaint.color = if (e.isRise) SUNRISE_COLOR else SUNSET_COLOR
            sunPaint.alpha = 200
            canvas.drawLine(x(e.epoch), plotT, x(e.epoch), plotB, sunPaint)
        }

        // Now line
        val nx = x(nowSec)
        val nowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink; alpha = 180; strokeWidth = 1.5f * d
            pathEffect = DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f)
        }
        inkCanvas.drawLine(nx, plotT, nx, plotB, nowPaint)

        // Temperature line, drawn last so it sits on top
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEMP_COLOR; style = Paint.Style.STROKE; strokeWidth = 1.5f * d
            strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
        }
        val path = Path()
        pts.forEachIndexed { i, p ->
            if (i == 0) path.moveTo(x(p.epoch), yT(p.tempF)) else path.lineTo(x(p.epoch), yT(p.tempF))
        }
        canvas.drawPath(path, line)

        canvas.restore()

        // "Now 45°" label: to the left of the line, so it stays clear of the markers ahead.
        // The temperature is in the color of its line, so it goes on the main bitmap.
        var labelR = nx - 3 * d
        text.textAlign = Paint.Align.RIGHT
        tempAt(pts, nowSec)?.let { temp ->
            val label = "${temp.roundToInt()}°"
            text.color = TEMP_COLOR
            canvas.drawText(label, labelR, plotT - 6 * d, text)
            labelR -= text.measureText(label) + 2 * d
        }
        text.color = ink
        inkCanvas.drawText("Now", labelR, plotT - 6 * d, text)
        val nowLabelL = labelR - text.measureText("Now")

        // ▲ sunrise / ▼ sunset markers above the plot. One that would cover the "Now" label is
        // left out; its colored line still shows.
        val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val s = 3.5f * d
        val base = plotT - 3 * d
        val marked = sunEvents.filter { x(it.epoch) + s <= nowLabelL || x(it.epoch) - s >= nx - 3 * d }
        marked.forEach { e ->
            val ex = x(e.epoch)
            marker.color = if (e.isRise) SUNRISE_COLOR else SUNSET_COLOR
            val tri = Path()
            if (e.isRise) {
                tri.moveTo(ex, base - 2 * s); tri.lineTo(ex - s, base); tri.lineTo(ex + s, base)
            } else {
                tri.moveTo(ex - s, base - 2 * s); tri.lineTo(ex + s, base - 2 * s); tri.lineTo(ex, base)
            }
            tri.close()
            canvas.drawPath(tri, marker)
        }

        // Their times, above them. No AM/PM: the marker already tells sunrise from sunset. On narrow
        // widgets the text shrinks a little, and a time that would still touch the one before is left out.
        val timeFormat = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm")
        val times = marked.map { x(it.epoch) to Instant.ofEpochSecond(it.epoch).atZone(zone).format(timeFormat) }
        val timeText = Paint(text).apply { textSize = 9 * d; color = ink; textAlign = Paint.Align.CENTER }
        val timeGap = 2 * d
        val fit = times.zipWithNext { (ax, a), (bx, b) ->
            (bx - ax - timeGap) / ((timeText.measureText(a) + timeText.measureText(b)) / 2f)
        }.minOrNull() ?: 1f
        timeText.textSize = 9 * d * fit.coerceIn(0.83f, 1f)
        var lastRight = Float.NEGATIVE_INFINITY
        times.forEach { (tx, label) ->
            val half = timeText.measureText(label) / 2f
            // A little less than timeGap, so rounding can't drop a time that was shrunk to fit
            if (tx - half < lastRight + timeGap * 0.75f) return@forEach
            inkCanvas.drawText(label, tx, plotT - 13 * d, timeText)
            lastRight = tx + half
        }

        // Y-axis labels. Left axis matches the temperature line.
        // Right axis is shared by rain and snow, so it's in the neutral ink color,
        // with the unit in place of the bottom "0".
        val mid = text.textSize * 0.35f
        text.color = TEMP_COLOR; text.textAlign = Paint.Align.RIGHT
        canvas.drawText("${tMax.toInt()}°", plotL - 4 * d, plotT + mid, text)
        canvas.drawText("${((tMin + tMax) / 2f).toInt()}°", plotL - 4 * d, plotT + plotH / 2f + mid, text)
        canvas.drawText("${tMin.toInt()}°", plotL - 4 * d, plotB + mid, text)

        // Left axis title, reading upward along the edge, clear of the numbers.
        // Shortened when the widget is too short for the full word.
        val title = listOf("Temperature", "Temp")
            .firstOrNull { text.measureText(it) <= plotH + 8 * d }
        if (title != null) {
            val titleX = 8 * d
            val titleY = plotT + plotH / 2f
            text.textAlign = Paint.Align.CENTER
            canvas.save()
            canvas.rotate(-90f, titleX, titleY)
            canvas.drawText(title, titleX, titleY, text)
            canvas.restore()
        }

        text.color = ink; text.textAlign = Paint.Align.LEFT
        inkCanvas.drawText("%.2f\"".format(pMax), plotR + 4 * d, plotT + mid, text)
        inkCanvas.drawText("in/h", plotR + 4 * d, plotB + mid, text)

        // Rain / snow legend in the right margin, only for types in the visible window,
        // and only if it fits between the axis labels above and below it
        val showRain = inView.any { it.rainInPerHr > 0f }
        val showSnow = inView.any { it.snowInPerHr > 0f }
        val sw = 6 * d
        var ly = plotT + plotH * 0.5f - (if (showRain && showSnow) 6 * d else 0f)
        val legend = listOfNotNull(
            if (showRain) "rain" to rainPaint else null,
            if (showSnow) "snow" to snowPaint else null,
        )
        if (plotH >= 22 * d + 12 * d * (legend.size - 1)) legend.forEach { (label, paint) ->
            canvas.drawRect(plotR + 4 * d, ly - sw / 2, plotR + 4 * d + sw, ly + sw / 2, paint)
            text.color = ink
            inkCanvas.drawText(label, plotR + 4 * d + sw + 3 * d, ly + mid, text)
            ly += 12 * d
        }

        // Day names with the high / low below, centered on the part of each day that's in view.
        // Each is skipped if that part is too narrow; the high / low may stick out a little,
        // which still leaves it clear of the next day's.
        text.textAlign = Paint.Align.CENTER
        val dayY = h - (if (showDayTemps) 16 else 5) * d
        days.forEach { day ->
            val left = x(day.atStartOfDay(zone).toEpochSecond()).coerceAtLeast(plotL)
            val right = x(day.plusDays(1).atStartOfDay(zone).toEpochSecond()).coerceAtMost(plotR)
            val lx = (left + right) / 2f
            val name = day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
            if (text.measureText(name) > right - left) return@forEach
            text.color = ink
            inkCanvas.drawText(name, lx, dayY, text)

            val temps = dayTemps[day.toEpochDay()]
            if (showDayTemps && temps != null) {
                val label = "${temps.highF.roundToInt()}°/${temps.lowF.roundToInt()}°"
                if (text.measureText(label) <= right - left + 6 * d) {
                    text.color = TEMP_COLOR
                    canvas.drawText(label, lx, h - 5 * d, text)
                }
            }
        }
        return result
    }

    /** Temperature at [t], read off the drawn line. Null if the data doesn't reach that time. */
    private fun tempAt(points: List<ForecastPoint>, t: Long): Float? {
        val (a, b) = points.zipWithNext().firstOrNull { (a, b) -> t in a.epoch..b.epoch } ?: return null
        if (a.epoch == b.epoch) return a.tempF
        return a.tempF + (b.tempF - a.tempF) * (t - a.epoch).toFloat() / (b.epoch - a.epoch).toFloat()
    }

    /** Text for screen readers. */
    fun describe(forecast: Forecast, nowSec: Long = System.currentTimeMillis() / 1000): String {
        val end = nowSec + Forecast.AHEAD_HOURS * HOUR
        val ahead = forecast.points.filter { it.epoch in nowSec..end }
        if (ahead.isEmpty()) return "Forecast not available"
        fun total(rate: (ForecastPoint) -> Float) =
            ahead.sumOf { rate(it).toDouble() * (it.periodEnd - it.periodStart) / HOUR }
        val rain = total { it.rainInPerHr }
        val snow = total { it.snowInPerHr }
        val current = tempAt(forecast.points, nowSec)?.let { "Now ${it.roundToInt()} degrees. " }.orEmpty()
        val summary = current + "3-day forecast: temperature %d to %d degrees, rain %.2f inches, snow %.2f inches of water".format(
            ahead.minOf { it.tempF }.roundToInt(),
            ahead.maxOf { it.tempF }.roundToInt(),
            rain,
            snow
        )
        val alerts = forecast.alerts.filter { it.end == null || it.end > nowSec }
        if (alerts.isEmpty()) return summary
        val fmt = DateTimeFormatter.ofPattern("EEE h a", Locale.getDefault())
        fun at(t: Long) = Instant.ofEpochSecond(t).atZone(ZoneId.systemDefault()).format(fmt)
        return summary + ". Alerts: " + alerts.joinToString("; ") { a ->
            val from = if (a.start <= nowSec) "now" else "from ${at(a.start)}"
            val until = a.end?.let { "until ${at(it)}" } ?: "until further notice"
            "${a.event} $from $until"
        }
    }

    private fun daysCovering(t0: Long, t1: Long, zone: ZoneId): List<LocalDate> {
        val first = Instant.ofEpochSecond(t0).atZone(zone).toLocalDate()
        val last = Instant.ofEpochSecond(t1).atZone(zone).toLocalDate()
        return generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
    }
}
