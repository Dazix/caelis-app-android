# Forecast Invariants

Invariants that were bugs once, or would be easy to break, in `domain/forecast/`, `data/forecast/`, `ui/forecast/` and `domain/solar/TwilightCalculator`. The forecast is the second part of the app that opens a network connection; the network rule itself is in `docs/invariants/security-privacy-and-release.md`. Do not undo these.

- **The phone's own position leaves only rounded to 0.1°, a saved place as entered.** The forecast
  offers "My location" like the AR screens, and the owner decided how much of it a third party learns:
  the cell of `ForecastRequest.approximate` (0.1°, about 10 km), never finer, and the screen asks for
  `ACCESS_COARSE_LOCATION` only (once per visit, after the forecast consent; a refusal leaves a card with
  "Allow" and "Choose place", never a blocked screen). `ForecastViewModel` reads the position only while
  the screen is resumed, GPS is chosen, the permission is granted and the consent is yes, accepts a fix
  up to 30 min old (`SolarLocationProvider.hasRecentPosition`: a forecast does not need a fresh
  satellite fix), and keys the observer on that cell, so walking about inside it fetches nothing new.
  The first exact fix in a cell stays on the device for the Sun's times and the terrain profile match;
  every URL point, the horizon points included, is derived from the rounded cell. Sync joins all three screens
  (`PlaceSelectionPolicy`, `PlaceSelectionPolicyTest`), GPS included; turning it off leaves each screen
  on the shared choice.
- **Only a position rounded by `ForecastRequest` reaches a URL.** `RoundedPoint` has a private constructor
  and one factory that rounds; `ForecastRequest` alone picks the grid and builds every URL (`weatherUrl`,
  `NOAA_KP_URL`), `ForecastClient` builds none (`NetworkIsolationTest` pins both). The saved place goes
  as entered, to four decimals (`PLACE_GRID_DEGREES`, ~10 m): the owner decided it, because the place is
  typed by the user, never the phone's position, and rounded to 0.1° a summit landed in the valley below,
  with the valley's temperature. "My location" goes through `approximate` (0.1°, `GRID_DEGREES`). Derived points sample an area and stay coarse: the horizon points 30 and
  80 km toward sunrise and sunset to 0.1° (`GRID_DEGREES`), the ring 7 km around the place to 0.01°
  (`SURROUNDINGS_GRID_DEGREES`). For the horizon points the bearing is rounded to 5° (`BEARING_STEP_DEGREES`) first, so the points and the cache key
  change weekly with the Sun's azimuth, not daily. `ForecastRequestTest` pins the rounding.
- **The Kp request carries no position.** The NOAA SWPC URL has no query at all; the forecast sends nothing
  about the user to it. The weather request carries the points and the variable list, no identifiers, no
  cookies, no body.
- **The forecast has its own consent, read on every request.** `forecast_network_consent` is separate from
  the terrain's. `null` is "never asked" (the screen offers the consent card and fetches nothing), `false`
  is Declined, which shows nothing at all, a cached forecast included: it would only grow older unseen. An
  unreadable store counts as "no". `ForecastClient` evaluates its `suspend () -> Boolean` per call and
  `ForecastRepository` reads the setting per request, so withdrawing stops the very next request. Without
  the `INTERNET` permission the screen says the forecast is unavailable.
  `ForecastRepositoryTest` pins "never asked, said no, or no permission means no call at all".
- **A failed Kp download leaves the weather standing.** The aurora is one card of five; the weather is
  shown and the Kp rows are whatever was cached.
- **A response with the wrong number of points is malformed and never kept.** A reply for fewer points
  than asked would put one place's sky on another's horizon; `ForecastRepository` checks the count before
  it writes the cache (found by `ForecastRepositoryTest`). An error body or garbage is malformed, not an
  empty forecast (`ForecastCodecTest`).
- **A missing model value is `null`, never 0.** A variable absent from the response or `null` in its
  series is unknown for that hour (`ForecastCodec`); a score that needs a layer it lacks returns null
  rather than a number made of zeros.
- **A score always carries its reasons, and the UI prints the band.** `GoldenScore` and the others return
  the reasons behind the number, and `ForecastScreen` shows the band name (`ScoreBand`), never colour
  alone.
- **The first look is the answer; the numbers open on a tap.** The first version printed every number of
  every score at once and the owner found it unreadable on the device. The day's card has one row per
  topic (icon, time, the band as a word on a pill, one plain sentence why: the scorer's worst reason
  first), and the percentages and "What does this mean?" are in the row's expanded part. The score shows
  only as a thin bar under a closed row (`ScoreBar`, for comparing rows without reading); opening the
  row thickens it and adds the number. Each row draws its event behind the whole closed row, the same
  in a one-line and a two-line row, kept at that height and faded out when opened (`ForecastMotifs`:
  plain shapes in the sky colours, about a quarter opaque, in the right part and faded towards the text,
  the night's Moon in that night's phase from `MoonPhaseShape`, mirrored south of the equator); stars or
  waves beside a letter read as punctuation, so nothing is drawn behind the text. The update time
  stands after the screen title (`ScreenScaffold(titleNote)`). A sea
  of fog that cannot be judged gets no row; the fog row's details say why. The hourly chart's light strip
  uses fixed sky colours (night, twilight, golden hour, day), not theme roles: on a monochrome dynamic
  palette the theme's shades were four greys, and shading the whole chart behind the cloud cells made
  cloud and night the same grey. Cloud cells have a 0-100 % scale in the legend, not "darker is more",
  which is backwards in the dark theme.
- **The sea of fog is not judged without a viewpoint height.** `FogOutlook` needs the viewpoint's height
  above sea level to compare with the pressure-level profile and returns "no height" without it. The
  height is the terrain profile's ground when the shared profile is this place's, else, for a saved place only, the height Open-Meteo reports for it, which is sent as entered and so is the elevation model's at the place itself (`ForecastViewModel.viewpointHeight`). "My location" is sent rounded to ~10 km, so the height reported there belongs to somewhere else: without a profile it has none.
  The sea of fog lies in the valleys, so it is judged on the place's own column and on each of the six
  columns of the ring (`ForecastRequest.SURROUNDINGS_*`), each against its own ground, and the best one
  counts: with the place sent exactly, its own column stands on the summit with nothing below it. The
  profile has every level from 1000 to 700 hPa (about 250 m apart); with 925/850/700 only, a summit at
  1000 m was compared with air 450 m above it. A viewpoint not clearly above the model's ground has
  nothing to look down on. `FogOutlookTest` pins it.
- **Twilight comes from the Sun's geometric elevation, found by bisection.** `TwilightCalculator` bisects
  `SolarPositionCalculator` against the depth's threshold, not a table or the refracted elevation, so
  astronomical darkness is the same quantity everywhere (`TwilightCalculatorTest`).
- **The cache is cache.** `cacheDir/forecast/` (not backed up, Android may reclaim it), file names a SHA-256
  hash of the rounded points so no coordinate is spelled out; time to live 1 h for weather, 30 min for Kp;
  data past it is shown stale with its age and the reason, not hidden. While a download runs, the cache
  is shown as `Ready(refreshing = true)`, stale by its age only and with no "refresh failed" banner; it
  was once marked stale because the refresh was forced, and every tap on refresh flashed the failure
  for the length of a successful download (`ForecastRepositoryTest`).
- **The bottom bar scrolls instead of ellipsizing.** With five places a label may not fit on a narrow phone
  in every language; `AppNavigationShell` scrolls the bar sideways rather than shortening a label.
  `NavigationBarLabelsTest` lays every label out at 360 dp in all five languages, measured with
  `maxIntrinsicWidth`, and fails on an ellipsized one.
- **`org.json` tests run under Robolectric.** The `org.json` in `android.jar` is stubbed in plain JVM unit
  tests, so `ForecastCodecTest` and `ForecastRepositoryTest` run under `RobolectricTestRunner`; a codec test
  that passes without it is not testing the codec.
- **The attribution is a licence condition.** "Weather data by Open-Meteo.com (CC BY 4.0). Kp forecast by
  NOAA Space Weather Prediction Center." stays on the screen and in Settings.
