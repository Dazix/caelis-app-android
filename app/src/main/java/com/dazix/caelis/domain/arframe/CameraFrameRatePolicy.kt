package com.dazix.caelis.domain.arframe

/**
 * The frame rate range the AR camera asks auto-exposure for.
 *
 * The overlay moves only when a new camera image arrives (it is drawn with the pose of the image it
 * is composited with, [PoseTimestampPolicy]), so the camera's frame rate is the overlay's. CameraX's
 * default on a Pixel 7 Pro is [15, 30], and auto-exposure uses the whole of it: already in a lit room
 * it exposed 30-40 ms at ISO 762 and the preview averaged 15.1 fps, wandering between 15 and 25, and
 * with the lens covered it sat at 15. Under a virtual place, with no camera and the live pose every
 * vsync, the same paths and skyline moved smoothly; with the camera they stepped unevenly. Dusk is
 * what Sun AR is used for.
 *
 * A fixed 30 caps the exposure at 33 ms: the picture is noisier in the dark (the gain makes up the
 * light), the overlay steps evenly at 30 Hz. Not 60: tried on the same phone, the camera delivered 58.9 fps
 * on a 120 Hz display and the picture looked jerkier in a pan than at 30, on top of halving the
 * longest exposure again.
 */
object CameraFrameRatePolicy {

    const val TARGET_FPS = 30

    /** An AE target frame rate range as `CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES` lists it. */
    data class FpsRange(val lower: Int, val upper: Int)

    /**
     * The range to request from [offered]: exactly [TARGET_FPS] fixed if listed, else the listed
     * range ending at [TARGET_FPS] with the highest floor. Null leaves the camera's default, which is
     * what a camera without either gets (a range above 30, or one that cannot reach it, is no better).
     */
    fun choose(offered: List<FpsRange>): FpsRange? =
        offered
            .filter { it.lower in 1..it.upper && it.upper == TARGET_FPS }
            .maxByOrNull { it.lower }
}
