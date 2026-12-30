package com.dazix.caelis.domain.arframe

/**
 * Whether the AR camera's focus is fixed at infinity instead of left to continuous autofocus.
 *
 * Everything the AR screens draw against (a ridge, the sun, the moon) is hundreds of metres away or
 * more. Continuous autofocus (`CONTINUOUS_PICTURE`) has nothing to hold on in fog, haze or a backlit
 * sky and goes hunting, and a Pixel's lens changes its magnification as it focuses (focus breathing):
 * the photographed skyline then swells and shrinks under an overlay that does not move, worst away
 * from the centre. On the field test above a sea of fog (2026-12-07) the skyline twitched sideways
 * only where it was faint. On a featureless table the AF had settled on its closest distance
 * (12.5 dioptres, 8 cm), i.e. it is free to go anywhere. The FOV is also measured for infinity.
 *
 * A camera without manual focus (fixed focus reports a minimum focus distance of 0) keeps its default.
 */
object CameraFocusPolicy {

    /** `LENS_FOCUS_DISTANCE` for infinity, dioptres. */
    const val INFINITY_DIOPTERS = 0f

    /** True when the camera can be focused by hand: `LENS_INFO_MINIMUM_FOCUS_DISTANCE` above 0. */
    fun lockAtInfinity(minimumFocusDistanceDiopters: Float?): Boolean =
        minimumFocusDistanceDiopters != null &&
            !minimumFocusDistanceDiopters.isNaN() &&
            minimumFocusDistanceDiopters > 0f
}
