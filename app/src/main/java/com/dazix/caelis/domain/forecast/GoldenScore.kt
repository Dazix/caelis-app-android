package com.dazix.caelis.domain.forecast

/** How a 0–100 score reads; the UI always prints the band's name next to the number, never colour alone. */
enum class ScoreBand {
    WEAK, DECENT, EXCELLENT;

    companion object {
        fun of(score: Int): ScoreBand = when {
            score >= 65 -> EXCELLENT
            score >= 40 -> DECENT
            else -> WEAK
        }
    }
}

/** Why a sunrise or sunset scored what it did, most important first. */
enum class GoldenReason {
    /** Mid and high cloud in the sweet spot: something for the light to land on. */
    GOOD_CANVAS,
    /** Almost no mid or high cloud: a clean gradient, but nothing lit up. */
    NO_CANVAS,
    /** The canvas is a closed deck that light cannot get under. */
    OVERCAST,
    /** Low cloud towards the Sun stops the light before it reaches the sky above you. */
    HORIZON_BLOCKED,
    /** Low cloud over the observer hides the sky. */
    LOW_CLOUD_HERE,
    /** Rain is likely at the time. */
    RAIN,
}

/**
 * Photogenic chance of one sunrise or sunset, 0–100, with the parts it is made of so the screen can say
 * why (focai's model: a canvas of mid/high cloud, a clear window on the horizon towards the Sun, and no
 * low cloud or rain over the observer). It is an estimate from a model forecast, not a promise.
 *
 * Fractions are 0..1; [horizonLow] is null when no horizon point came back (the window then counts
 * as neither open nor closed).
 */
data class GoldenScore(
    val score: Int,
    val canvas: Double,
    val horizonLow: Double?,
    val localLow: Double,
    val precipitationProbability: Double,
    val reasons: List<GoldenReason>,
) {
    val band: ScoreBand get() = ScoreBand.of(score)
}

object GoldenScoring {

    /**
     * @param local the observer's hour nearest the event.
     * @param towardSun the hours nearest the event at the points towards the Sun, nearest first.
     * @return null without the local hour or its cloud layers.
     */
    fun score(local: WeatherHour?, towardSun: List<WeatherHour?>): GoldenScore? {
        if (local == null) return null
        val low = local.cloudLow?.div(100.0) ?: return null
        val mid = local.cloudMid?.div(100.0) ?: return null
        val high = local.cloudHigh?.div(100.0) ?: return null
        // Mid and high decks overlap at random: the chance a line of sight hits either.
        val canvas = 1.0 - (1.0 - mid) * (1.0 - high)
        val horizonLow = towardSun.mapNotNull { it?.cloudLow?.div(100.0) }.maxOrNull()
        val horizonTotal = towardSun.mapNotNull { it?.cloudTotal?.div(100.0) }.maxOrNull()
        val rain = (local.precipitationProbability ?: 0.0) / 100.0

        val canvasFactor = canvasFactor(canvas)
        // A far point under a closed deck of any height dims the light as well, less than low cloud does.
        val windowFactor = (1.0 - (horizonLow ?: 0.0)) * (if ((horizonTotal ?: 0.0) > 0.9) 0.6 else 1.0)
        val localFactor = 1.0 - 0.85 * low
        val rainFactor = 1.0 - 0.7 * rain - (if ((local.precipitationMm ?: 0.0) >= 0.2) 0.2 else 0.0)
        val score = (100.0 * canvasFactor * windowFactor * localFactor * rainFactor.coerceAtLeast(0.0))
            .coerceIn(0.0, 100.0)

        val reasons = buildList {
            if (rain >= 0.5) add(GoldenReason.RAIN)
            if (low >= 0.6) add(GoldenReason.LOW_CLOUD_HERE)
            if ((horizonLow ?: 0.0) >= 0.5) add(GoldenReason.HORIZON_BLOCKED)
            when {
                canvas >= 0.9 -> add(GoldenReason.OVERCAST)
                canvas < 0.1 -> add(GoldenReason.NO_CANVAS)
                canvas in 0.25..0.8 -> add(GoldenReason.GOOD_CANVAS)
            }
        }
        return GoldenScore(
            score = Math.round(score).toInt(),
            canvas = canvas,
            horizonLow = horizonLow,
            localLow = low,
            precipitationProbability = rain,
            reasons = reasons,
        )
    }

    /**
     * 0..1 for a canvas fraction: a clear sky still glows a little (0.35), broken cloud between 30 and
     * 70 % is the best there is, and a closed deck falls to 0.15.
     */
    internal fun canvasFactor(canvas: Double): Double = when {
        canvas <= 0.0 -> 0.35
        canvas < 0.3 -> 0.35 + (canvas / 0.3) * 0.65
        canvas <= 0.7 -> 1.0
        canvas >= 1.0 -> 0.15
        else -> 1.0 - (canvas - 0.7) / 0.3 * 0.85
    }
}
