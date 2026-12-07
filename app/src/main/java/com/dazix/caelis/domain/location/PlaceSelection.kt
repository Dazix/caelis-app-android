package com.dazix.caelis.domain.location

/** The screens that can look at a virtual place: the two AR screens and the forecast. */
enum class PlaceScreen { SUN_AR, NIGHT_SKY, FORECAST }

/**
 * Which saved place each screen shows; `null` is the phone's own GPS position (the forecast sends it
 * only rounded to ~10 km, `ForecastRequest.approximate`).
 *
 * By default the screens choose independently (planning a sunrise somewhere else must not move the
 * stars you are standing under). With [sync] on, all three screens read and write [shared]. The
 * forecast once kept its own choice so that a shared GPS could never reach it; the owner reversed that
 * once the phone's position was sent approximate only.
 */
data class PlaceSelection(
    val sync: Boolean = false,
    val shared: String? = null,
    val sunAr: String? = null,
    val nightSky: String? = null,
    val forecast: String? = null,
)

/**
 * Pure transitions of [PlaceSelection]. Toggling sync never changes what a screen shows at that
 * moment: switching it on adopts the choice of the screen the switch was pressed on, switching it
 * off hands the shared choice to every screen.
 */
object PlaceSelectionPolicy {

    fun selectedFor(selection: PlaceSelection, screen: PlaceScreen): String? =
        if (selection.sync) selection.shared else own(selection, screen)

    fun select(selection: PlaceSelection, screen: PlaceScreen, id: String?): PlaceSelection =
        when {
            selection.sync -> selection.copy(shared = id)
            else -> when (screen) {
                PlaceScreen.SUN_AR -> selection.copy(sunAr = id)
                PlaceScreen.NIGHT_SKY -> selection.copy(nightSky = id)
                PlaceScreen.FORECAST -> selection.copy(forecast = id)
            }
        }

    fun setSync(selection: PlaceSelection, sync: Boolean, fromScreen: PlaceScreen): PlaceSelection =
        when {
            sync == selection.sync -> selection
            sync -> selection.copy(sync = true, shared = own(selection, fromScreen))
            else -> selection.copy(
                sync = false,
                sunAr = selection.shared,
                nightSky = selection.shared,
                forecast = selection.shared,
            )
        }

    /** A deleted place falls back to GPS everywhere it was chosen. */
    fun onPlaceDeleted(selection: PlaceSelection, id: String): PlaceSelection =
        selection.copy(
            shared = selection.shared.takeUnless { it == id },
            sunAr = selection.sunAr.takeUnless { it == id },
            nightSky = selection.nightSky.takeUnless { it == id },
            forecast = selection.forecast.takeUnless { it == id },
        )

    /** Slots pointing at a place that no longer exists read as GPS. */
    fun resolve(selection: PlaceSelection, screen: PlaceScreen, places: List<SavedPlace>): SavedPlace? {
        val id = selectedFor(selection, screen) ?: return null
        return places.firstOrNull { it.id == id }
    }

    private fun own(selection: PlaceSelection, screen: PlaceScreen): String? =
        when (screen) {
            PlaceScreen.SUN_AR -> selection.sunAr
            PlaceScreen.NIGHT_SKY -> selection.nightSky
            PlaceScreen.FORECAST -> selection.forecast
        }
}
