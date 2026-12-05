package com.dazix.caelis.ui.forecast

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import com.dazix.caelis.domain.forecast.MoonPhaseShape
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** What a row of the day's card draws behind itself. */
sealed interface ForecastMotif {
    data object Sunrise : ForecastMotif
    data object Sunset : ForecastMotif
    data object Fog : ForecastMotif
    data object SeaOfFog : ForecastMotif
    data class Night(val moon: MoonPhaseShape) : ForecastMotif
    data object Aurora : ForecastMotif
}

/** The motif's own colours, a lighter set on a dark card and a deeper one on a light card. */
private class MotifPalette(dark: Boolean) {
    val sun = if (dark) Color(0xFFFFC56B) else Color(0xFFE59A1E)
    val sunset = if (dark) Color(0xFFF08A4B) else Color(0xFFD9622B)
    val golden = GoldenColor
    val twilight = TwilightColor
    val fog = if (dark) Color(0xFFC9D3E0) else Color(0xFF8394AB)
    val mountain = if (dark) TwilightColor else Color(0xFF3E4C78)
    val star = if (dark) Color(0xFFE8EEFF) else TwilightColor
    val moon = if (dark) Color(0xFFF4F1E0) else Color(0xFF8C7A3C)
    val aurora = if (dark) Color(0xFF5BE3A0) else Color(0xFF239A62)
    val night = if (dark) NightColor else NightColor.copy(alpha = 0.45f)
}

/**
 * Draws [motif] behind the row's header, in its right part, faded towards the text and the bottom so
 * the words stay on a clean background; the verdict pill is opaque and sits on top. Plain shapes, no
 * images, built once per size ([drawWithCache]). [headerHeightPx] bounds it to the header, so an opened
 * row does not stretch it over its details.
 */
fun Modifier.forecastMotif(motif: ForecastMotif?, dark: Boolean, headerHeightPx: Float): Modifier {
    if (motif == null) return this
    return drawWithCache {
        val palette = MotifPalette(dark)
        val h = min(size.height, headerHeightPx.takeIf { it > 0f } ?: size.height)
        val left = size.width * 0.36f
        val w = size.width - left
        // The layer spans the whole width: its edge at [left] left a hairline where it was antialiased.
        val bounds = Rect(0f, 0f, size.width, h)
        val layer = Paint().apply { alpha = if (dark) 0.26f else 0.32f }
        val fadeIn = Brush.horizontalGradient(0f to Color.Transparent, 0.5f to Color.Black, startX = left, endX = size.width)
        val fadeOut = Brush.verticalGradient(0.6f to Color.Black, 1f to Color.Transparent, startY = 0f, endY = h)
        onDrawBehind {
            drawContext.canvas.saveLayer(bounds, layer)
            translate(left = left) { drawMotif(motif, palette, Size(w, h)) }
            drawRect(fadeIn, topLeft = bounds.topLeft, size = bounds.size, blendMode = BlendMode.DstIn)
            drawRect(fadeOut, topLeft = bounds.topLeft, size = bounds.size, blendMode = BlendMode.DstIn)
            drawContext.canvas.restore()
        }
    }
}

private fun DrawScope.drawMotif(motif: ForecastMotif, p: MotifPalette, box: Size) {
    when (motif) {
        ForecastMotif.Sunrise -> sun(p, box, rising = true)
        ForecastMotif.Sunset -> sun(p, box, rising = false)
        ForecastMotif.Fog -> fog(p, box)
        ForecastMotif.SeaOfFog -> seaOfFog(p, box)
        is ForecastMotif.Night -> night(p, box, motif.moon)
        ForecastMotif.Aurora -> aurora(p, box)
    }
}

/** A sun on the horizon under a warm sky: higher and yellow with rays at dawn, sinking and orange at dusk. */
private fun DrawScope.sun(p: MotifPalette, box: Size, rising: Boolean) {
    val (w, h) = box
    val horizon = h * 0.8f
    val r = h * 0.26f
    val cx = w * 0.93f
    val cy = if (rising) horizon - r * 0.15f else horizon + r * 0.1f
    val sunColor = if (rising) p.sun else p.sunset
    val sky = if (rising) {
        Brush.verticalGradient(0f to Color.Transparent, 1f to p.golden, endY = horizon)
    } else {
        Brush.verticalGradient(0f to Color.Transparent, 0.45f to p.twilight.copy(alpha = 0.6f), 1f to p.sunset, endY = horizon)
    }
    drawRect(sky, size = Size(w, horizon))
    clipRect(bottom = horizon) { drawCircle(sunColor, r, Offset(cx, cy)) }
    if (rising) {
        for (i in 0..5) {
            val a = (-160.0 + i * 28.0) * PI / 180.0
            val dx = cos(a).toFloat()
            val dy = sin(a).toFloat()
            drawLine(
                sunColor,
                Offset(cx + dx * r * 1.3f, cy + dy * r * 1.3f),
                Offset(cx + dx * r * 1.7f, cy + dy * r * 1.7f),
                strokeWidth = h * 0.04f,
                cap = StrokeCap.Round,
            )
        }
    }
    drawLine(sunColor, Offset(0f, horizon), Offset(w, horizon), strokeWidth = h * 0.025f, cap = StrokeCap.Round)
}

private fun wave(w: Float, y: Float, amplitude: Float, wavelength: Float, phase: Float, from: Float = 0f): Path =
    Path().apply {
        val steps = 32
        for (i in 0..steps) {
            val x = from + (w - from) * i / steps
            val py = y + amplitude * sin(2 * PI * x / wavelength + phase).toFloat()
            if (i == 0) moveTo(x, py) else lineTo(x, py)
        }
    }

/** Lying bands of mist. */
private fun DrawScope.fog(p: MotifPalette, box: Size) {
    val (w, h) = box
    val stroke = Stroke(width = h * 0.075f, cap = StrokeCap.Round)
    for (i in 0..3) {
        val path = wave(w * 0.95f, h * (0.3f + 0.17f * i), h * 0.035f, w * 0.38f, i * 0.9f, from = w * (0.3f + 0.08f * (i % 2)))
        drawPath(path, p.fog.copy(alpha = 0.6f - i * 0.1f), style = stroke)
    }
}

/** Two summits standing out of a fog layer filling the valley. */
private fun DrawScope.seaOfFog(p: MotifPalette, box: Size) {
    val (w, h) = box
    val far = Path().apply {
        moveTo(w * 0.48f, h); lineTo(w * 0.76f, h * 0.36f); lineTo(w * 1.02f, h); close()
    }
    val near = Path().apply {
        moveTo(w * 0.12f, h); lineTo(w * 0.44f, h * 0.18f); lineTo(w * 0.76f, h); close()
    }
    drawPath(far, p.mountain.copy(alpha = 0.7f))
    drawPath(near, p.mountain)
    val layer = wave(w, h * 0.66f, h * 0.04f, w * 0.45f, 0.5f).apply {
        lineTo(w, h); lineTo(0f, h); close()
    }
    drawPath(layer, p.fog)
}

/** Kept to the right of the text: a dot beside a letter read as punctuation. */
private val STARS = listOf(
    0.5f to 0.14f, 0.62f to 0.62f, 0.7f to 0.1f, 0.78f to 0.2f, 0.84f to 0.66f,
    0.97f to 0.56f, 0.56f to 0.4f, 0.93f to 0.7f, 0.66f to 0.3f, 0.99f to 0.08f,
)

private fun DrawScope.stars(p: MotifPalette, box: Size, count: Int = STARS.size) {
    val (w, h) = box
    STARS.take(count).forEachIndexed { i, (x, y) ->
        drawCircle(p.star, radius = h * (if (i % 3 == 0) 0.028f else 0.018f), center = Offset(w * x, h * y))
    }
}

/** Stars and the Moon in tonight's phase, its dark part faintly drawn like earthshine. */
private fun DrawScope.night(p: MotifPalette, box: Size, moon: MoonPhaseShape) {
    val (w, h) = box
    drawRect(Brush.verticalGradient(0f to p.night, 1f to Color.Transparent), size = box)
    stars(p, box)
    val r = h * 0.16f
    val c = Offset(w * 0.88f, h * 0.26f)
    drawCircle(p.moon.copy(alpha = 0.22f), r, c)
    translate(c.x, c.y) {
        scale(scaleX = if (moon.litOnRight) 1f else -1f, scaleY = 1f, pivot = Offset.Zero) {
            drawPath(litPart(r, moon), p.moon)
        }
    }
}

/** The lit right half plus or minus half the terminator ellipse, centred on the origin. */
private fun litPart(r: Float, moon: MoonPhaseShape): Path {
    val tw = (r * moon.terminatorWidth.toFloat()).coerceAtLeast(0.01f)
    return Path().apply {
        moveTo(0f, -r)
        arcTo(Rect(-r, -r, r, r), -90f, 180f, false)
        // From the bottom back to the top: through the right for a crescent, the left for a gibbous Moon.
        arcTo(Rect(-tw, -r, tw, r), 90f, if (moon.gibbous) 180f else -180f, false)
        close()
    }
}

/** Curtains of light over a few stars, sharp at the bottom and fading upwards. */
private fun DrawScope.aurora(p: MotifPalette, box: Size) {
    val (w, h) = box
    stars(p, box, count = 6)
    val bottom = h * 0.82f
    for (i in 0..2) {
        val top = h * (0.16f + 0.1f * i)
        val curtain = wave(w, top, h * 0.07f, w * (0.5f + 0.12f * i), i * 1.3f).apply {
            lineTo(w, bottom - i * h * 0.06f); lineTo(0f, bottom - i * h * 0.06f); close()
        }
        val brush = Brush.verticalGradient(
            0f to Color.Transparent,
            1f to p.aurora.copy(alpha = 0.85f - i * 0.2f),
            startY = top - h * 0.07f,
            endY = bottom,
        )
        drawPath(curtain, brush)
    }
}
