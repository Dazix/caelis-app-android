package com.dazix.caelis.domain.arframe

/**
 * ψ (the rotation vector's heading minus the game vector's, [YawOffset]) over the last second or so,
 * so that the heading lock's correction can be taken at the instant of the pose it corrects.
 *
 * The overlay is drawn with the pose of the camera image (50-90 ms old by then, [PoseTimestampPolicy]),
 * and the lock's correction `lockedψ − ψ` turns that rotation-vector pose into the gyro-held one. Taken
 * with the newest ψ instead of ψ at the image's instant, the correction was off by however much ψ moved
 * in between: every step of the magnetometer fusion (the very thing the lock exists to cancel) came
 * through for those few frames as a sideways twitch of the whole skyline after an alignment.
 *
 * Fixed-size and allocation-free; one thread (the sensor callbacks and the frame loop share the main
 * looper).
 */
class PsiHistory(capacity: Int = DEFAULT_CAPACITY) {

    private val timestamps = LongArray(capacity)
    private val values = FloatArray(capacity)
    private var head = 0 // next slot to write
    private var size = 0

    val isEmpty: Boolean get() = size == 0

    fun clear() {
        head = 0
        size = 0
    }

    /** Adds ψ for [timestampNs]; samples must come in time order (an older one is ignored). */
    fun add(timestampNs: Long, psiDegrees: Float) {
        if (size > 0 && timestampNs < timestamps[index(size - 1)]) return
        timestamps[head] = timestampNs
        values[head] = psiDegrees
        head = (head + 1) % timestamps.size
        if (size < timestamps.size) size++
    }

    /**
     * ψ at [timestampNs]: the newest sample taken at or before it. Before the oldest sample it is the
     * oldest, after the newest the newest; NaN when empty. Nearest-before rather than interpolated:
     * the pairs come every 5-10 ms and ψ moves far less in that time than the twitch this removes.
     */
    fun at(timestampNs: Long): Float {
        if (size == 0) return Float.NaN
        // Newest first: the instant asked for is almost always within the last few samples.
        for (k in size - 1 downTo 0) {
            val i = index(k)
            if (timestamps[i] <= timestampNs) return values[i]
        }
        return values[index(0)]
    }

    /** Slot of the k-th oldest sample. */
    private fun index(k: Int): Int = (head - size + k + timestamps.size) % timestamps.size

    companion object {
        /** About 1.3 s at 200 Hz, well past [PoseTimestampPolicy.MAX_FRAME_AGE_NS]. */
        const val DEFAULT_CAPACITY = 256
    }
}
