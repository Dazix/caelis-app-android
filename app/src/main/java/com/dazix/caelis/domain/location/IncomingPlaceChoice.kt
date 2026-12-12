package com.dazix.caelis.domain.location

/**
 * What the "Continue" button of a shared place may do. The sheet used to offer two buttons that
 * excluded each other, so a place could not be saved and have its terrain fetched in one go.
 */
object IncomingPlaceChoice {
    /** Radius the Offline terrain form is opened with: the smallest of its options, a quick download. */
    const val PREFETCH_RADIUS_KM = 50

    /**
     * Needs a position either way, at least one box ticked, and a name only for saving: a downloaded
     * region can be named in the form it opens, a saved place is listed by its name and would be blank.
     */
    fun canContinue(save: Boolean, download: Boolean, name: String, hasPosition: Boolean): Boolean =
        hasPosition && (save || download) && (!save || name.isNotBlank())

    /** Saving without a name is the one reason Continue is disabled that the user cannot see; the sheet says it. */
    fun nameMissing(save: Boolean, name: String): Boolean = save && name.isBlank()
}
