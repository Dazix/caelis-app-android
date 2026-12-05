package com.dazix.caelis.domain.location

import com.dazix.caelis.domain.horizon.HorizonProfile
import com.dazix.caelis.domain.solar.GeoLocation
import java.time.ZoneId
import kotlin.math.abs

/**
 * Where an AR screen computes the sky from, and what that allows.
 *
 * @property location the observer the Sun, Moon, stars and terrain are computed for.
 * @property place the saved place, or null for the phone's own position.
 * @property zone the zone every time is shown in: the place's own, else the phone's.
 * @property canRequestProfile whether a terrain profile may be asked for now. GPS needs a fix (the
 *   default Prague fallback must never be turned into a skyline); a saved place is exact by definition.
 * @property autoAlignAllowed matching the camera against the terrain is only meaningful where the
 *   phone actually is.
 * @property cameraWanted the camera picture shows where the phone is; behind a virtual place it
 *   would put this street under that skyline, so a neutral backdrop replaces it.
 */
data class Observer(
    val location: GeoLocation,
    val place: SavedPlace?,
    val zone: ZoneId,
    val canRequestProfile: Boolean,
    val autoAlignAllowed: Boolean,
    val cameraWanted: Boolean,
) {
    val isVirtual: Boolean get() = place != null

    /**
     * What a drag does on Sun AR. Where the phone is, it calibrates the compass against the real
     * skyline. Under a virtual place there is nothing to calibrate against, and a drag that did
     * nothing left turning the phone as the only way to look round a place planned from elsewhere,
     * so it pans the sky instead (sensors held, nothing stored).
     */
    val dragPans: Boolean get() = isVirtual
}

/** See [ObserverPolicy.profileRequestKey]. */
data class ProfileRequestKey(val placeId: String?, val latitude: Double, val longitude: Double)

/**
 * Pure decision of the [Observer]. Magnetic declination is deliberately not in it: it corrects the
 * physical compass where the phone is, so it stays on the GPS position under a virtual place.
 */
object ObserverPolicy {

    fun observe(gps: GeoLocation, hasGpsFix: Boolean, place: SavedPlace?, deviceZone: ZoneId): Observer =
        if (place != null) {
            Observer(
                location = place.toGeoLocation(),
                place = place,
                zone = place.zone(),
                canRequestProfile = true,
                autoAlignAllowed = false,
                cameraWanted = false,
            )
        } else {
            Observer(
                location = gps,
                place = null,
                zone = deviceZone,
                canRequestProfile = hasGpsFix,
                autoAlignAllowed = true,
                cameraWanted = true,
            )
        }

    /**
     * Whether a stored [profile] was computed for [location], to the 0.001° the profile store rounds
     * to. `HorizonRepository` holds one profile for the whole app, so the screen not in front may
     * still see the other screen's place for a moment; drawing it would put a foreign skyline here.
     */
    fun profileBelongsTo(profile: HorizonProfile, location: GeoLocation): Boolean =
        abs(round3(profile.observer.latitude) - round3(location.latitude)) < SAME_SPOT_DEG &&
            abs(round3(profile.observer.longitude) - round3(location.longitude)) < SAME_SPOT_DEG

    /**
     * What a terrain request for [observer] depends on, or null while none may be made: the place,
     * and the position to the 0.001° (~110 m) `HorizonRepository` rounds a request to. A screen asks
     * again only when this changes. Debouncing the observer itself never fired under GPS: fused, GPS
     * and network each report every second, every report is a new observer, and the profile of a
     * screen switched from a virtual place back to GPS was never asked for until the screen was left
     * and entered again.
     */
    fun profileRequestKey(observer: Observer): ProfileRequestKey? =
        if (!observer.canRequestProfile) {
            null
        } else {
            ProfileRequestKey(observer.place?.id, round3(observer.location.latitude), round3(observer.location.longitude))
        }

    private fun round3(v: Double) = Math.round(v * 1000.0) / 1000.0

    private const val SAME_SPOT_DEG = 0.0015
}
