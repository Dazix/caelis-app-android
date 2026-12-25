package com.dazix.caelis.data

/**
 * Granular debugging and diagnostic preferences.
 * All flags default to false so production behavior is unaffected unless explicitly enabled.
 */
data class DebugPreferences(
    /** Enable constellation activation / focus region indicator in Night Sky AR. */
    val enableNightSkyFocusRegion: Boolean = false,
    /** Display real-time terrain horizon metrics (Auto-Range km and active DEM tile count) in AR views. */
    val showTerrainMetrics: Boolean = false,
    /** Physical touch target radius in dp for celestial body hit-testing in Night Sky AR. */
    val starTapRadiusDp: Int = DEFAULT_STAR_TAP_RADIUS_DP,
    /** Visualize celestial hit-test radius circle upon tapping in Night Sky AR. */
    val showTapRadiusIndicator: Boolean = false,
    /**
     * Log what the compass warning is decided from (`CaelisCompass`), debug builds only: the switch
     * is not shown in a release, whose log must not carry the position-dependent expected field.
     */
    val logCompass: Boolean = false,
    /**
     * Draw the rotation vector's tilt as it is, without bringing it back onto gravity after a swing
     * (`TiltRecovery`): an A/B switch for telling the correction's own jitter from the hand's.
     */
    val disableTiltRecovery: Boolean = false,
    /**
     * Screenshot mode, debug builds only: the AR screens leave out the compass chip. Store
     * screenshots once cut it out of the captures, which broke the sky grid where it had been.
     */
    val screenshotMode: Boolean = false,
) {
    /**
     * Whether the AR screens hide the compass chip. Never in a release, whatever is stored: there
     * the chip is the user's only sign that the overlay may point the wrong way.
     */
    fun hidesHeadingChip(isDebugBuild: Boolean): Boolean = isDebugBuild && screenshotMode

    /** True if any debug or diagnostic feature is currently turned on. */
    val anyEnabled: Boolean
        get() = enableNightSkyFocusRegion ||
            showTerrainMetrics ||
            showTapRadiusIndicator ||
            logCompass ||
            disableTiltRecovery ||
            screenshotMode ||
            starTapRadiusDp != DEFAULT_STAR_TAP_RADIUS_DP

    companion object {
        const val DEFAULT_STAR_TAP_RADIUS_DP = 48
        const val MIN_STAR_TAP_RADIUS_DP = 16
        const val MAX_STAR_TAP_RADIUS_DP = 120
        const val STEP_STAR_TAP_RADIUS_DP = 4
    }
}
