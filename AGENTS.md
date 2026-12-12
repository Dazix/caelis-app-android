# Working in this repository

Android intervalometer: presses the shutter inside another app through an AccessibilityService. What the
app is: `README.md`; build, release, architecture: `docs/DEVELOPMENT.md`. This file: how to work on it
without breaking it.

## Non-negotiables

1. **The attached phone is a person's daily driver.** Snapshot every setting you change over adb and
   restore it, also when the run fails halfway (restore in `trap`/`finally`). Use
   `scripts/a11y_setup.sh` + `scripts/a11y_teardown.sh`, not hand-rolled `settings put`.
2. **Device work only in the development user** (`ANDROID_USER_ID` from `scripts/env.local.sh`), never
   the primary profile. `--user "$ANDROID_USER_ID"` on every adb command that takes it; assert
   `adb shell am get-current-user` returns it before starting. Install with
   `adb install -r --user "$ANDROID_USER_ID" …`, never `:app:installDebug` (installs for every user).
3. **Delete the photos a test run created, with retries**: a frame still being written refuses a shell
   delete for seconds and is invisible to `content query` while pending, so absence from the query is
   no proof.
4. **Never weaken a test to get green**: no `@Ignore`, deleted assertions, lint baselines or
   `tools:ignore`. A wrong test is made *stricter*, with the reason stated.
5. **Evidence before claims.** Nothing passes until you ran it and saw the output. Gradle exits 0 on
   skipped tests: read the result XML.
6. **No tests or builds while planning (any plan mode), researching, answering questions or editing
   Markdown/docs.** Tests belong only to verification after code changes.
7. **Commit only on explicit user request.** Conventional commits (`feat(...)`, `fix(...)`,
   `refactor(...)`, `test(...)`), changes as bullet points, ending with the committing agent's trailer
   `Co-authored-by: <AgentName> <agent-email>` (e.g. `Co-authored-by: Antigravity <antigravity@google.com>`,
   `Co-authored-by: Claude <noreply@anthropic.com>`).

## Toolchain

Nothing Android is on `PATH`. `ADB`, `JAVA_HOME`, `ANDROID_USER_ID` come from `scripts/env.local.sh`
(gitignored; template `scripts/env.example.sh`):

```bash
. scripts/env.local.sh
JAVA_HOME="$JAVA_HOME" ./gradlew <tasks>
"$ADB" …
```

`scripts/*.sh` source `scripts/env.sh` themselves and abort rather than guess when a value is missing.

AGP 9.3.1 · Gradle 9.5.0 · Kotlin 2.3.20 · compileSdk 37 (`compileSdkMinor = 1`, `android-37.1`) ·
minSdk 30 · targetSdk 37 · JVM 17. Filament 1.77.1 (raw, no SceneView) draws both AR skies and the
camera picture. `com.google.ar:core` 1.56.0 is a dependency, started only after the user turns ARCore
on in Settings (consent: `docs/invariants/security-privacy-and-release.md`). A Geospatial API key is
optional (`geospatial.api.key` in `local.properties` or `CAELIS_GEOSPATIAL_API_KEY`); without it the
build is fully working.

Build traps:
- Do **not** apply `org.jetbrains.kotlin.android` (Kotlin is built into AGP 9). Current AndroidX
  refuses AGP below 9.1.
- `androidx.compose.material3` is pinned to `1.5.0-alpha26` in `gradle/libs.versions.toml`, ahead of
  the Compose BOM, on purpose: BOM 1.4.0 keeps `MaterialShapes`, `LoadingIndicator`, `ButtonGroup`,
  `FloatingToolbar`, the flexible app bars and `MotionScheme.expressive()` out of the public API, so
  the app cannot build in Material 3 Expressive with it. Do not "fix" the pin.

## Gates and scoped test suites

During development run only the suite(s) the change touches (6-7 s each); `all` and device tests are
the final verification before a commit.

```bash
scripts/run_tests.sh caelis    # intervalometer, service, overlay, planner, calibration, stability, custom modes, Studio, repo-wide checks, translation parity
scripts/run_tests.sh solar     # Sun & Moon, ephemeris, AR projection, terrain horizon, skyline matching, tile cache and download
scripts/run_tests.sh nightsky  # night sky AR, Meeus math, FlatBuffers catalog, overlay & hit test, sky materials, sky names
scripts/run_tests.sh forecast  # forecast: twilight, golden/fog/night-sky/aurora scores, Open-Meteo and SWPC parsing, cache, places
scripts/run_tests.sh all       # full gate: all suites + assemble + lint, i.e.
# JAVA_HOME="$JAVA_HOME" ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug --rerun-tasks
scripts/run_instrumented.sh [Filter]   # device tests in the dev user, e.g. ScreenOffTest, StarCatalogDeviceTest
scripts/e2e_pixel_camera.sh    # end-to-end proof: real Pixel camera, real photos
```

Read totals (`tests` / `failures` / `errors` / `skipped`) from
`app/build/test-results/testDebugUnitTest/*.xml`, not the console. Baseline: **1825 JVM tests (547
intervalometer, 1006 solar/horizon/pose, 511 night sky, 116 forecast, plus 31 in `docs`), 53 instrumented, 0 failures,
0 skips, lint 0 errors.** Less is a regression. The suites sum to 386 more than the total: the shared
packages below run in more than one suite, so not adding up is not a regression.

`run_tests.sh` filters by package; a new `domain/` package is in **no** suite until added.
- `solar`: `domain.solar`, `domain.horizon`, `domain.map`, `data.horizon`, `ar.*`.
- `nightsky`: `domain.nightsky`, `ui.nightsky`.
- `forecast`: `domain.forecast`, `data.forecast`, `ui.forecast`, `domain.solar.TwilightCalculatorTest`, `domain.location`, `data.location`.
- both: `domain.arframe`, `ar.scene`, `domain.location`, `data.location`.
- `caelis`: `service`, `overlay`, `domain.stability`, `domain.studio`, `domain.cameramode`,
  `SettingsMappingTest` (ARCore consent keys), `NetworkIsolationTest`, `WorkflowHardeningTest`,
  `ExportedComponentsTest`, `LogPrivacyTest`, `ReleaseBuildTest`.
- `docs.*`: only under `all`.

Consent off means zero ARCore calls: proven in `ar.pose.ArCoreSessionControllerTest`.

`scripts/README.md` documents the harness: snapshot keys, why the accessibility list is *cycled*, not
written, why instrumented tests re-enable the service, the debug fake camera (`--ez unlabeled true`
forces the coordinate path), the broadcasts that start a session from the shell.

## Layout and who owns what

| Package | Rule |
| --- | --- |
| `domain/` | Pure Kotlin, no Android imports, all unit-tested. |
| `domain/solar/` | Sun and Moon ephemeris (PSA), rise/set incl. terrain, golden hour, twilight, day trajectories; `TwilightCalculator` (geometric-elevation bisection, also used by the forecast). |
| `domain/horizon/` | Terrain horizon, no network: `.hgt` decoder, peaks (`HorizonLandmark`, `.peaks` codec, `LandmarkVisibility`), ray-marched 1440-sample `HorizonProfile`, `HorizonRangeEstimator`, auto-alignment fit (`SkylineExtractor`, `SkylineMatcher`). |
| `domain/arframe/` | Filament-sky geometry and pose hand-over decisions, no ARCore types: projection (`SkyProjector`, `HorizonMeshBuilder`, …), camera crop (`CameraBackgroundUv`), `PoseTimestampPolicy`, heading (`HeadingLock`, `HeadingFusion`), `PoseArbiter` (which tracker draws), `CameraOwnerPolicy` (who owns the camera). |
| `domain/nightsky/` | Meeus GMST/LST, RA/Dec to Az/Alt, culling, star optics, planets, constellations, DSOs, meteor showers, `CelestialVisibilityCalculator`, search, `SkyNames`. |
| `domain/map/` | Offline-terrain picker, pure Kotlin: `WebMercator` (also meant for a later mapsforge layer), `BasemapCodec` (reads `res/raw/basemap.bin`, made by `data_pipeline/generate_basemap.py`), `TileSelection` (`Circle` = only the intersected tiles, `Tiles`), `OfflineDraft`, `DownloadConfirmPolicy`, `MapGesturePolicy`, `PlaceLabelDeclutter`. Never a network call. |
| `domain/location/` | Virtual places: `SavedPlace` + codec, `IncomingPlaceParser` (text only, short links never followed), `PlaceSelectionPolicy`, `ObserverPolicy` (where the sky is computed from and what that allows). |
| `domain/stability/` | "Phone in hand, not on a tripod": `HandheldDetector` (gyroscope, 3 s window), `HandheldPolicy`. |
| `domain/cameramode/` | Custom camera modes recorded over the camera app (`CustomCameraMode`, `RecordingPolicy`); finding a recorded step on the live screen (`StepMatchPolicy`). |
| `domain/studio/` | Studio, a video or stacked photo from a session's photos: `SessionPick`, `OutputPlan`, `Stacks`, `DeflickerCurve`, `OutputName`. |
| `ar/` | AR camera and sensors: `OrientationTracker` (True North, calibration), `CameraFovCalculator`, `CameraPreview` (CameraX), `CameraFrameSource` (camera image to GPU; test seam `CameraBackgroundSink`), `SolarLocationProvider` (GPS), `SkylineAligner` (takes `CameraFrameGeometry`, so CameraX and ARCore frames share one fit). |
| `ar/pose/` | `ArCoreSessionController`: the only place a `com.google.ar.core.Session` is constructed, resumed or installed, behind per-call consent; the only importer of ARCore types. ARCore-free rest: `PoseSource` (sensor or ARCore), `PoseHandoff`, `SkyPoseRig` (camera owner, per-vsync decision), `ArCoreHost` behind the `ArFrameSource` seam. |
| `ar/scene/` | Filament sky renderer of both AR screens: `SkySurface`, `NightSkyScene`, `SunArScene`, `CameraBackground`, batches, marks (`SpriteAtlas`, `LabelBatch`, `GlyphBatch`), `TerrainRing`, `SkyPalette`. Materials: `app/src/main/materials/`, compiled by `compileFilamentMaterials`. |
| `data/` | DataStore settings (`SettingsStore`, advanced), ARCore + Geospatial consent (`ArCoreSettings`: both default off, Geospatial never on without ARCore), `SessionRepository`, `SessionHistoryStore`. |
| `data/horizon/` | `DemTileDownloader`: **one of the two files in the app that touch the network** (the other is `data/forecast/ForecastClient.kt`). Tile import, mmap DEM and peak tile caches, profile codec (v4 carries named peaks in every language), `ProfileNamer`, `HorizonRepository` orchestrating them. |
| `domain/forecast/` | Photographer's forecast, pure Kotlin: `ForecastRequest` (builds every URL, `RoundedPoint` the only position that may be sent), `GoldenScore`, `FogOutlook`, `NightSkyScore`, `AuroraOutlook`, `ForecastPlanner`/`ForecastDay`, `ForecastModel`. |
| `data/forecast/` | **Second network file:** `ForecastClient` (Open-Meteo, NOAA SWPC; own consent per call). `ForecastCodec` (org.json), `ForecastRepository` (process singleton, cache in `cacheDir/forecast/`). |
| `data/nightsky/` | FlatBuffers catalog accessors, hand-kept in step with `night_sky.fbs` and `data_pipeline/generate_catalog.py` (no `flatc` in the build); `SkyNamesResource` loads `res/raw*/sky_names.tsv` for the locale. |
| `data/location/` | `SavedPlaceRepository` (process singleton): places and selection in `filesDir/locations/` (out of cloud backup), atomic writes. |
| `data/map/` | `BasemapHolder` (built-in world map, decoded once); `UserMapStore` (the user's mapsforge `.map` files: SAF URIs + names in `SettingsStore`, read grant kept per file, opened through `openFileDescriptor` into one `MultiMapDataStore`; a file with no grant, gone or invalid is *unavailable*, never a crash); `MapGraphics` (mapsforge's `AndroidGraphicFactory`, created on first use, not at app start). No mapsforge tile download or online tile source class may be referenced (`TileDownloadLayer`, `OnlineTileSource`); `NetworkIsolationTest` stays at two files. |
| `data/studio/`, `media/` | Studio input (`MediaStoreFrames`, `FrameSource`, settings) and work (`VideoEncoder`, `StackRunner`, `OutputWriter`, `PhotoInfoReader`). |
| `service/` | The accessibility service owns the session: `SessionEngine` state machine, `ShutterDispatcher` the only thing that taps, `CameraProfiles` data, `RunStateStore` the durable run. |
| `overlay/` | Floating panel and calibration overlay. Timing/placement decisions go in framework-free, unit-tested `OverlayPolicy` and `PanelPlacement`, not in view code. |
| `notify/` | `SessionNotifications` (re-arms its own tick, never posts while unattached); `TerrainNotifications` (download progress, own channel and id). |
| `verify/` | Optional MediaStore check; owns the question of *whose* row counts. |
| `monitor/` | `BatteryMonitor`, `StorageMonitor`, `MotionMonitor` (gyroscope for the "phone in hand" warning, `MotionSource` seam). |
| `ui/` | `MainActivity`, Compose screens, Material 3 Expressive theme (`CaelisTheme`). Settings: ARCore/Geospatial switches and disclosures. `rememberSkyPoseRig` ties a `SkyPoseRig` to an AR screen's lifecycle and consent; `PoseSourceChip` shows only after ARCore consent. Custom modes: `CustomModesScreen`, `CustomModeEditScreen`. |
| `ui/solar/`, `ui/nightsky/`, `ui/horizon/`, `ui/studio/` | Sun AR; Night Sky AR (`NightSkyGpuSky` GPU sky, `NightSkyRenderer` CPU overlay and tap hit test); Offline terrain + `TerrainDebugOverlay` (no standalone Terrain AR screen) and its full-screen area picker (`OfflineTerrainMapScreen`, `BasemapCanvas` draws the built-in map, `MapGestures`; `data/map/BasemapHolder` loads it); Studio. |
| `ui/forecast/` | Forecast screen (fifth bottom-bar place; the bar scrolls, labels never ellipsized): `ForecastScreen`, `ForecastCharts`, `ForecastViewModel`. |
| `ui/location/` | Places UI of both AR screens: `PlacesSheet`, `PlacesButton`, `IncomingPlaceSheet`; coordinate field `ui/CoordinateInputField`, shared with Offline terrain. |
| `site/` (repo root) | https://caelis-app.com: `template.html`, `strings.json`, `assets/`; `scripts/build_site.py` builds untracked `site/dist/`, `pages.yml` deploys from `main`. Screenshots cropped so the top bar (may show coordinates) stays out. |

`ShutterAccessibilityService`'s `==== INTEGRATION POINT ====` block holds the only calls into the
notification and the panel.

## Invariants that were bugs once

Each was found by review or on the device and is covered by a test; do not undo them. **Read the
matching file before editing that area:**

| When working on… | Read |
| --- | --- |
| `ar/`, `ar/pose/`, `ar/scene/`, `domain/arframe/`, `ui/solar/`, `ui/nightsky/` (camera, gestures); AR camera/FOV/compass/ARCore/Filament | `docs/invariants/ar-pose-and-camera.md` |
| `domain/horizon/`, `data/horizon/`, `domain/location/`, `data/location/`, `ui/horizon/`, `ui/location/`; GPS/DEM/peaks | `docs/invariants/horizon-and-places.md` |
| `domain/nightsky/`, `data/nightsky/`, `ui/nightsky/` | `docs/invariants/nightsky.md` |
| `domain/forecast/`, `data/forecast/`, `ui/forecast/`; the forecast network client | `docs/invariants/forecast.md` (and `docs/invariants/security-privacy-and-release.md` for what it sends) |
| `service/`, `overlay/`, `domain/stability/`, `domain/cameramode/`, `ui/CustomMode*`, `monitor/`, `notify/`, `verify/`, permissions | `docs/invariants/intervalometer-and-overlay.md` |
| Network isolation, manifest `<queries>`/backup, consent, signing/R8, dependency verification, `.github/workflows/`, `release-notes/` + release scripts, `site/privacy.json` | `docs/invariants/security-privacy-and-release.md` |

Studio (`domain/studio/`, `data/studio/`, `media/`, `ui/studio/`) has no file yet. A new invariant goes
into the matching file; a new area gets its own file, a row here and in every agent's path-scoped rules
mirroring this table (Claude Code: `.claude/rules/`, which loads the file by itself).

## Conventions

- **Comments explain *why*, especially why not.** Most record an observed failure. Changing such code:
  update the comment. Removing the guard: remove the comment and say what replaced it.
- **Release notes**: a PR with a user-noticeable change adds one line to every
  `release-notes/<locale>.txt` (one per store listing language, same place). For the user: what they now
  see or can do, no class names, no "fix(...)". Only add lines: an edited released line goes out again as
  new, a deleted one is just not sent. Each language's unreleased lines plus bullets must fit Play's 500
  characters; merge lines when not. The `release notes` CI job checks all of it.
- **Strings**: every user-visible string is a resource in English (`values/`), Czech, Slovak, Polish,
  German (`values-cs/`, `-sk/`, `-pl/`, `-de/`; no `-de-rAT`, nothing differs for Austria). Countable
  nouns are `<plurals>` (cs/sk/pl `one`/`few`/`many`/`other`, de `one`/`other`); for "x of y" the
  quantity is the **total**, not the running count. Keep translations about as long as English or
  Czech: the overlay panel and navigation bar have no room (`OverlayPanelLayoutTest` lays the panel out
  in every language). `TranslationParityTest` pins keys, plural forms, format arguments, debug strings,
  sky names and one store listing per language, and lists what a new language still lacks; its store
  listing comes in a separate PR ("Adding a language" in `docs/DEVELOPMENT.md`). Never branch on the
  language in code; night-sky names: `res/raw*/sky_names.tsv` (`docs/invariants/nightsky.md`).
- **Compose**: colour, shape, type, motion from the theme (`MaterialTheme.*`, `ExpressiveMotion`,
  `ExpressiveType`). In a card use `LocalContentColor`, not a colour role, unless the colour means
  something (an error is `colorScheme.error`). Icon-only controls have a content description; touch
  targets ≥ 48dp; no state signalled by colour alone.
- **Tests**: a decision expressible as a pure function goes in `domain/` or a policy object with a JVM
  test. Device behaviour gets an instrumented test that fails loudly, never skips.

## Style of work

- Do the whole task; report what happened, including failures and what you left out.
- Verify a subagent's or another agent's "success": several "green" reports here were not.
- Leave the device restored at session end and report it with the values, not a claim.
