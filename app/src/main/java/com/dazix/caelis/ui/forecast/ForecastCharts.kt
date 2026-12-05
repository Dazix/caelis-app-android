package com.dazix.caelis.ui.forecast

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dazix.caelis.R
import com.dazix.caelis.domain.forecast.AuroraSlot
import com.dazix.caelis.domain.forecast.ForecastDay
import com.dazix.caelis.domain.solar.SolarPositionCalculator
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val HourWidth: Dp = 30.dp
private val CloudRow: Dp = 18.dp
private val RowGap: Dp = 4.dp
private val TempHeight: Dp = 56.dp
private val LightRow: Dp = 12.dp
private val AxisHeight: Dp = 18.dp

/**
 * The light of the day in sky colours: night, twilight, golden hour, day. These are fixed on purpose,
 * not theme roles: on a monochrome dynamic palette the theme gave four greys that could not be told
 * apart, and the colours of the sky are what the row means. They also differ in lightness.
 */
internal val NightColor = Color(0xFF1B2440)
internal val TwilightColor = Color(0xFF5468A8)
internal val GoldenColor = Color(0xFFF2A93B)
private val DayColor = Color(0xFF9CC7F0)

/**
 * One day hour by hour: high, mid and low cloud as rows of cells filled in proportion to the cover
 * (the legend shows the 0-100 % scale; the number is in the description for a screen reader), the
 * chance of rain as bars, the temperature as a line, and a strip of the day's light (night, twilight,
 * golden hour, day) from the Sun's own elevation. The light once shaded the whole chart behind the
 * clouds, and the two greys could not be told apart on the device.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HourlyTimeline(day: ForecastDay, time: DateTimeFormatter, zone: ZoneId) {
    val hours = day.hours
    if (hours.isEmpty()) return
    val labels = listOf(
        stringResource(R.string.forecast_row_high),
        stringResource(R.string.forecast_row_mid),
        stringResource(R.string.forecast_row_low),
        stringResource(R.string.forecast_row_rain),
    )
    val tempLabel = stringResource(R.string.forecast_row_temperature)
    val lightLabel = stringResource(R.string.forecast_row_light)
    val summary = stringResource(R.string.forecast_timeline_description)
    val hourFormat = remember(zone) { DateTimeFormatter.ofPattern("H", Locale.getDefault()).withZone(zone) }

    val content = LocalContentColor.current
    val scheme = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer()
    val axisStyle = MaterialTheme.typography.labelSmall.copy(color = content.copy(alpha = 0.7f))
    val location = day.sun.location
    // Sun elevation at each hour's middle, computed once per day, not per frame.
    val elevations = remember(day.date, location) {
        hours.map { SolarPositionCalculator.computePosition(it.time.plusSeconds(1800), location).elevationDegrees }
    }

    Row(verticalAlignment = Alignment.Top) {
        Column(
            modifier = Modifier.padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(RowGap),
        ) {
            labels.forEach { label ->
                Box(Modifier.height(CloudRow), contentAlignment = Alignment.CenterStart) {
                    Text(label, style = MaterialTheme.typography.labelSmall)
                }
            }
            Box(Modifier.height(TempHeight), contentAlignment = Alignment.CenterStart) {
                Text(tempLabel, style = MaterialTheme.typography.labelSmall)
            }
            Box(Modifier.height(LightRow), contentAlignment = Alignment.CenterStart) {
                Text(lightLabel, style = MaterialTheme.typography.labelSmall)
            }
        }
        Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            val totalHeight = CloudRow * 4 + RowGap * 5 + TempHeight + LightRow + AxisHeight
            Canvas(
                modifier = Modifier
                    .width(HourWidth * hours.size)
                    .height(totalHeight)
                    .semantics { contentDescription = summary },
            ) {
                val hw = HourWidth.toPx()
                val row = CloudRow.toPx()
                val gap = RowGap.toPx()
                val tempTop = (row + gap) * 4
                val tempH = TempHeight.toPx()
                val lightTop = tempTop + tempH + gap
                val light = LightRow.toPx()
                val axisTop = lightTop + light

                hours.forEachIndexed { i, h ->
                    // Cloud rows: high, mid, low; an empty cell keeps a faint track so the grid reads.
                    listOf(h.cloudHigh, h.cloudMid, h.cloudLow).forEachIndexed { r, cover ->
                        drawRect(
                            color = content.copy(alpha = cloudAlpha(cover)),
                            topLeft = Offset(i * hw + 1f, r * (row + gap)),
                            size = Size(hw - 2f, row),
                        )
                    }
                    // Rain: a bar as tall as its probability.
                    val p = ((h.precipitationProbability ?: 0.0) / 100.0).toFloat()
                    val rainTop = 3 * (row + gap)
                    drawRect(
                        color = scheme.primary.copy(alpha = 0.85f),
                        topLeft = Offset(i * hw + hw * 0.2f, rainTop + row * (1 - p)),
                        size = Size(hw * 0.6f, row * p),
                    )
                    // The day's light by the Sun's elevation.
                    val e = elevations[i]
                    val tint = when {
                        e < -12.0 -> NightColor
                        e < -4.0 -> TwilightColor
                        e < 6.0 -> GoldenColor
                        else -> DayColor
                    }
                    drawRect(tint, Offset(i * hw, lightTop), Size(hw, light))
                }

                val temps = hours.mapNotNull { it.temperatureC }
                if (temps.isNotEmpty()) {
                    val lo = temps.min() - 1.0
                    val hi = temps.max() + 1.0
                    fun y(v: Double) = (tempTop + tempH - ((v - lo) / (hi - lo)) * tempH).toFloat()
                    // Temperature only: the dew point line needed a legend of its own to be read, and
                    // what it was for (fog) is said by the fog row in words.
                    val path = Path()
                    var started = false
                    hours.forEachIndexed { i, h ->
                        val v = h.temperatureC
                        if (v == null) {
                            started = false
                            return@forEachIndexed
                        }
                        val x = i * hw + hw / 2
                        if (!started) path.moveTo(x, y(v)) else path.lineTo(x, y(v))
                        started = true
                    }
                    drawPath(path, scheme.primary, style = Stroke(width = 2.dp.toPx()))
                    // Temperature numbers every three hours.
                    hours.forEachIndexed { i, h ->
                        val t = h.temperatureC ?: return@forEachIndexed
                        if (i % 3 != 1) return@forEachIndexed
                        val label = textMeasurer.measure("${t.roundToInt()}°", axisStyle)
                        val ty = (y(t) - label.size.height - 2f).coerceIn(tempTop, tempTop + tempH - label.size.height)
                        drawText(label, topLeft = Offset(i * hw + hw / 2 - label.size.width / 2, ty))
                    }
                }

                // Sunrise and sunset as vertical marks.
                listOfNotNull(day.sun.sunriseUtc, day.sun.sunsetUtc).forEach { event ->
                    val x = xOf(event, hours.first().time, hw)
                    if (x in 0f..size.width) {
                        drawLine(scheme.tertiary, Offset(x, 0f), Offset(x, axisTop), strokeWidth = 2.dp.toPx())
                    }
                }

                // Hour axis.
                hours.forEachIndexed { i, h ->
                    if (i % 3 != 0) return@forEachIndexed
                    val label = textMeasurer.measure(hourFormat.format(h.time), axisStyle)
                    drawText(label, topLeft = Offset(i * hw + 2f, axisTop + 2f))
                }
            }
        }
    }
    // The legend names every shade the chart uses; the chart alone left them to be guessed.
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.forecast_legend_clouds), style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.width(4.dp))
        Text("0", style = MaterialTheme.typography.labelSmall)
        Box(
            Modifier
                .width(72.dp)
                .height(12.dp)
                .background(
                    Brush.horizontalGradient(listOf(content.copy(alpha = cloudAlpha(0.0)), content.copy(alpha = cloudAlpha(100.0)))),
                    RoundedCornerShape(3.dp),
                ),
        )
        Text(stringResource(R.string.forecast_legend_full, 100), style = MaterialTheme.typography.labelSmall)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LegendSwatch(NightColor, stringResource(R.string.forecast_legend_night))
        LegendSwatch(TwilightColor, stringResource(R.string.forecast_legend_twilight))
        LegendSwatch(GoldenColor, stringResource(R.string.forecast_legend_golden))
        LegendSwatch(DayColor, stringResource(R.string.forecast_legend_day))
    }
    Text(
        stringResource(
            R.string.forecast_sun_times,
            day.sun.sunriseUtc?.let { time.format(it) } ?: "—",
            day.sun.sunsetUtc?.let { time.format(it) } ?: "—",
        ),
        style = MaterialTheme.typography.labelSmall,
    )
}

/** A cloud cell's opacity: a faint track at 0 %, nearly solid at 100 %; the legend uses the same scale. */
private fun cloudAlpha(cover: Double?): Float = (0.08 + (cover ?: 0.0) / 100.0 * 0.82).toFloat()

@Composable
private fun LegendSwatch(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .size(14.dp)
                .background(color, RoundedCornerShape(3.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(3.dp)),
        )
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

private fun xOf(instant: Instant, first: Instant, hourWidthPx: Float): Float =
    ((instant.epochSecond - first.epochSecond) / 3600f) * hourWidthPx

/** Kp per three hours as bars with the value on top; a line marks the Kp the observer needs. */
@Composable
fun KpBars(slots: List<AuroraSlot>, threshold: Double, time: DateTimeFormatter) {
    val scheme = MaterialTheme.colorScheme
    val content = LocalContentColor.current
    val textMeasurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall.copy(color = content.copy(alpha = 0.8f))
    val description = stringResource(R.string.forecast_kp_description)
    val slotWidth = 34.dp
    val barArea = 64.dp
    Canvas(
        modifier = Modifier
            .width(slotWidth * slots.size)
            .height(barArea + 36.dp)
            .semantics { contentDescription = description },
    ) {
        val w = slotWidth.toPx()
        val h = barArea.toPx()
        val top = 16.dp.toPx()
        slots.forEachIndexed { i, s ->
            val kp = s.slot.kp.toFloat()
            val bh = (kp / 9f) * h
            val color = when {
                s.slot.kp >= threshold -> scheme.primary
                else -> scheme.outline
            }
            drawRect(
                color = color,
                topLeft = Offset(i * w + w * 0.2f, top + h - bh),
                size = Size(w * 0.6f, bh),
            )
            val value = textMeasurer.measure(String.format(Locale.getDefault(), "%.0f", s.slot.kp), style)
            drawText(value, topLeft = Offset(i * w + w / 2 - value.size.width / 2, top + h - bh - value.size.height))
            if (i % 2 == 0) {
                val t = textMeasurer.measure(time.format(s.slot.start), style)
                drawText(t, topLeft = Offset(i * w + 2f, top + h + 4f))
            }
        }
        if (threshold <= 9.0) {
            val y = top + h - (threshold.toFloat() / 9f) * h
            drawLine(
                scheme.error,
                Offset(0f, y),
                Offset(size.width, y),
                strokeWidth = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f)),
            )
        }
    }
}
