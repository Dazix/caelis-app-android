package com.dazix.caelis.domain.map

import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.OfflineRegion
import com.dazix.caelis.domain.solar.CoordinateParseResult
import com.dazix.caelis.domain.solar.GeoCoordinateParser
import java.util.Locale

/** Where the map was left, kept with the draft so coming back from the form does not throw the view away. */
data class MapCamera(val lat: Double, val lon: Double, val zoom: Double)

/** What the form says about the selection; the screen turns it into text (and the plural, from the total). */
sealed interface SelectionSummary {
    data object None : SelectionSummary
    data class Circle(val radiusKm: Int, val lat: Double, val lon: Double) : SelectionSummary
    data class Tiles(val count: Int) : SelectionSummary
}

/**
 * Everything the Offline terrain form and its map picker share while a region is being prepared:
 * the name, the typed coordinates, both selection styles and the map's view. It lives in the view
 * model, so it survives the trip form to map and back, and is dropped on leaving Offline terrain.
 *
 * It is not `SelectionState`: there the circle always exists, here the centre is unknown until the
 * user types or taps one, and a circle placed at a made-up spot would be downloaded as chosen.
 * The rules are the same: each style keeps its own state, the first switch to tiles seeds them from
 * the circle, and later circle changes never wipe hand-made tile edits.
 */
data class OfflineDraft(
    val name: String = "",
    val coordsText: String = "",
    val style: SelectionStyle = SelectionStyle.CIRCLE,
    val radiusKm: Int = DEFAULT_RADIUS_KM,
    val circleCenter: GeoPoint? = null,
    val tiles: TileSelection.Tiles? = null,
    val tilesSeeded: Boolean = false,
    val camera: MapCamera? = null,
    /** The phone's position was offered once as the starting centre; clearing the field is not undone on return. */
    val locationOffered: Boolean = false,
) {
    fun circle(): TileSelection.Circle? =
        circleCenter?.let { TileSelection.Circle(it.lat, it.lon, radiusKm) }

    fun selection(): TileSelection? = when (style) {
        SelectionStyle.CIRCLE -> circle()
        SelectionStyle.TILES -> tiles ?: TileSelection.Tiles(emptySet())
    }

    fun selectedTiles(): Set<DemTileKey> = selection()?.tiles() ?: emptySet()

    fun withName(value: String): OfflineDraft = copy(name = value)

    /** Typing sets the circle's centre; text that does not parse leaves no centre, so nothing stale is downloaded. */
    fun withCoordsText(text: String): OfflineDraft {
        val parsed = (GeoCoordinateParser.parse(text) as? CoordinateParseResult.Success)?.location
        return copy(
            coordsText = text,
            circleCenter = parsed?.let { GeoPoint(it.latitude, it.longitude) },
        )
    }

    /** A tap on the map: the same centre, written back into the text field the user can still edit. */
    fun withCenter(lat: Double, lon: Double): OfflineDraft {
        val wrapped = MapViewport.wrapLon(lon)
        return copy(
            coordsText = String.format(Locale.US, "%.5f, %.5f", lat, wrapped),
            circleCenter = GeoPoint(lat, wrapped),
        )
    }

    fun withRadius(km: Int): OfflineDraft = copy(radiusKm = TileSelection.Circle.snapRadius(km.toDouble()))

    fun withStyle(newStyle: SelectionStyle): OfflineDraft {
        if (newStyle == SelectionStyle.TILES && !tilesSeeded) {
            val seeded = circle()?.toTiles()
            return copy(
                style = newStyle,
                tiles = seeded ?: tiles ?: TileSelection.Tiles(emptySet()),
                // Without a circle there was nothing to seed from; the next switch may still do it.
                tilesSeeded = seeded != null,
            )
        }
        return copy(style = newStyle)
    }

    fun toggle(key: DemTileKey): OfflineDraft = editTiles { it.toggle(key) }

    fun paint(key: DemTileKey, adding: Boolean): OfflineDraft = editTiles { it.paint(key, adding) }

    private fun editTiles(edit: (TileSelection.Tiles) -> TileSelection.Tiles): OfflineDraft =
        copy(tiles = edit(tiles ?: TileSelection.Tiles(emptySet())), tilesSeeded = true)

    /**
     * Starts an untouched draft at the phone's position, once: the form used to open with it, and it is
     * what a user who just wants the place they stand at expects. A typed, tapped or handed-over centre
     * is never replaced.
     */
    fun offerLocation(lat: Double, lon: Double): OfflineDraft = when {
        locationOffered -> this
        circleCenter != null || coordsText.isNotBlank() -> copy(locationOffered = true)
        else -> withCenter(lat, lon).copy(locationOffered = true)
    }

    fun withCamera(value: MapCamera): OfflineDraft = copy(camera = value)

    fun summary(): SelectionSummary = when (style) {
        SelectionStyle.CIRCLE -> circleCenter
            ?.let { SelectionSummary.Circle(radiusKm, it.lat, it.lon) }
            ?: SelectionSummary.None
        SelectionStyle.TILES ->
            (tiles?.keys?.size ?: 0).let { if (it == 0) SelectionSummary.None else SelectionSummary.Tiles(it) }
    }

    /** A named, non-empty selection; a circle also needs its centre, which `selectedTiles` already implies. */
    fun canDownload(): Boolean = name.isNotBlank() && selectedTiles().isNotEmpty()

    fun shape(): OfflineRegion.Shape = when (style) {
        SelectionStyle.CIRCLE -> circleCenter
            ?.let { OfflineRegion.Shape.Circle(it.lat, it.lon, radiusKm) }
            ?: OfflineRegion.Shape.TileSet
        SelectionStyle.TILES -> OfflineRegion.Shape.TileSet
    }

    companion object {
        /** The smallest radius the form used to offer, kept as the start: a quick download. */
        const val DEFAULT_RADIUS_KM = 50

        /** A place handed over from elsewhere: a circle around it, nothing for the user to open. */
        fun fromPlace(name: String, lat: Double, lon: Double, radiusKm: Int = DEFAULT_RADIUS_KM): OfflineDraft =
            OfflineDraft(name = name, radiusKm = TileSelection.Circle.snapRadius(radiusKm.toDouble()))
                .withCenter(lat, lon)
    }
}

/** Where the map opens, and how far in. */
object MapInitialView {
    private const val EUROPE_LAT = 50.0
    private const val EUROPE_LON = 10.0
    private const val EUROPE_ZOOM = 3.5
    private const val PHONE_ZOOM = 7.5

    /**
     * The form's centre, else the phone's position, else Europe; the camera the user left wins over
     * all three, so a return from the form shows what was there.
     */
    fun choose(
        saved: MapCamera?,
        formCenter: GeoPoint?,
        radiusKm: Int,
        phone: GeoPoint?,
        minSidePx: Double,
    ): MapCamera = when {
        saved != null -> saved
        formCenter != null -> MapCamera(formCenter.lat, formCenter.lon, fitCircleZoom(formCenter.lat, radiusKm, minSidePx))
        phone != null -> MapCamera(phone.lat, phone.lon, PHONE_ZOOM)
        else -> MapCamera(EUROPE_LAT, EUROPE_LON, EUROPE_ZOOM)
    }

    /** The zoom at which a circle of [radiusKm] fills about 60 % of the screen's shorter side. */
    fun fitCircleZoom(lat: Double, radiusKm: Int, minSidePx: Double): Double {
        val diameterAtZoomZero = 2.0 * radiusKm * MapGesturePolicy.pxPerKm(lat, 0.0)
        val zoom = Math.log(0.6 * minSidePx / diameterAtZoomZero) / Math.log(2.0)
        return zoom.coerceIn(MapGesturePolicy.MIN_ZOOM, MapGesturePolicy.MAX_ZOOM)
    }
}
