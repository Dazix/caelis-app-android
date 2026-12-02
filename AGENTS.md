# Working in this repository

Android intervalometer. It presses the shutter inside another app through an
AccessibilityService. Read `README.md` first for what the app is (and `docs/DEVELOPMENT.md` for the build, release and architecture detail); this file is how to work on it
without breaking it.

## Non-negotiables

1. **The attached phone is a person's daily driver, not a lab device.** Every setting you change over
   adb must be snapshotted before and restored after — including when the run fails halfway, so the
   restore belongs in a `trap`/`finally`. Use `scripts/a11y_setup.sh` + `scripts/a11y_teardown.sh`
   rather than hand-rolling `settings put`.
2. **All device work happens in the dedicated development user, never the phone's primary profile.**
   Its id is `ANDROID_USER_ID` from `scripts/env.local.sh`. Pass `--user "$ANDROID_USER_ID"` on every
   adb command that takes it, and assert `adb shell am get-current-user` returns that id before
   starting instead of assuming. Install with `adb install -r --user "$ANDROID_USER_ID" …`, never
   `:app:installDebug` — that installs for every user.
3. **Delete the photos a test run created.** Retry the deletes: a frame the camera has not finished
   writing refuses a shell delete for several seconds and is invisible to `content query` while
   pending, so "the query no longer lists it" is not proof it is gone.
4. **Never weaken a test to get green.** No `@Ignore`, no deleted assertions, no lint baselines, no
   `tools:ignore` to silence a warning. If a test is wrong, fix it to be *stricter* and say why.
5. **Evidence before claims.** Do not say something passes without having run it and seen the output.
   Gradle exits 0 on skipped tests — read the result XML.
6. **No tests during planning or documentation.** When planning (any plan mode), researching, answering
   questions, or creating/editing Markdown and documentation files, NEVER run unit tests, instrumented
   tests, or build commands. Test suites belong strictly in the verification step AFTER code changes.
7. **Commit only on explicit user request**, never proactively. A commit follows conventional commits
   (`feat(...)`, `fix(...)`, `refactor(...)`, `test(...)`), lists its changes as bullet points, and ends
   with the trailer of the agent that made it: `Co-authored-by: <AgentName> <agent-email>` (e.g.
   `Co-authored-by: Antigravity <antigravity@google.com>`, `Co-authored-by: Claude <noreply@anthropic.com>`).

## Toolchain

Nothing Android is on `PATH`. The paths live in `scripts/env.local.sh` (gitignored; template in
`scripts/env.example.sh`), which is where `ADB`, `JAVA_HOME` and `ANDROID_USER_ID` come from:

```bash
. scripts/env.local.sh          # ADB, JAVA_HOME, ANDROID_USER_ID for this machine
JAVA_HOME="$JAVA_HOME" ./gradlew <tasks>
"$ADB" …
```

The `scripts/*.sh` harness sources `scripts/env.sh` itself, so it needs none of that done by hand —
and it aborts rather than guessing when a value is missing.

AGP 9.3.1 · Gradle 9.5.0 · Kotlin 2.3.20 · compileSdk 37 (`compileSdkMinor = 1`, platform
`android-37.1`) · minSdk 30 · targetSdk 37 · JVM target 17.

Filament 1.77.1 (raw, no SceneView) draws both AR skies and the camera picture. `com.google.ar:core`
1.56.0 is a dependency, but nothing in the app starts it unless the user has turned ARCore on in
Settings (see the consent invariants in `docs/invariants/security-privacy-and-release.md`); a Geospatial API key, if you have one, goes in
`local.properties` as `geospatial.api.key` or in `CAELIS_GEOSPATIAL_API_KEY`, and a build without one is
a fully working build.

Two AGP 9 facts that each cost a build cycle: the `org.jetbrains.kotlin.android` plugin must **not** be
applied (Kotlin support is built into AGP 9), and current AndroidX releases refuse AGP below 9.1.

`androidx.compose.material3` is pinned to `1.5.0-alpha26` in `gradle/libs.versions.toml`, ahead of the
Compose BOM. This is deliberate: the BOM's 1.4.0 ships the Material 3 Expressive tokens but keeps
`MaterialShapes`, `LoadingIndicator`, `ButtonGroup`, `FloatingToolbar`, the flexible app bars and
`MotionScheme.expressive()` out of its public API, so an app cannot actually build in the expressive
system with it. Do not "fix" the pin back to the BOM.

## The gates and scoped test suites

Unit tests are partitioned by domain to keep iteration fast (6-7 s). **During development run only the
suite(s) the change touches**; `all` and the device tests are the final verification before a commit
(non-negotiable 6 says when not to run any):

```bash
# 1. Scoped domain test runners (fast JVM execution):
scripts/run_tests.sh caelis         # intervalometer, service, overlay, planner, calibration, stability, custom modes, Studio, repo-wide checks, translation parity
scripts/run_tests.sh solar          # Sun & Moon, ephemeris, AR projection, terrain horizon, skyline matching, tile cache and download
scripts/run_tests.sh nightsky       # night sky AR, Meeus math, FlatBuffers catalog, overlay & hit test, sky materials, sky names

# 2. Full gate before final commit (all suites + assemble + Android Lint):
scripts/run_tests.sh all
# or directly:
# JAVA_HOME="$JAVA_HOME" ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug --rerun-tasks

# 3. Instrumented device tests on dedicated dev user (when testing device behaviour):
scripts/run_instrumented.sh                    # optional filter: scripts/run_instrumented.sh ScreenOffTest
scripts/run_instrumented.sh StarCatalogDeviceTest

# 4. The end-to-end proof: real Pixel camera, real photos
scripts/e2e_pixel_camera.sh
```

Read the totals from `app/build/test-results/testDebugUnitTest/*.xml` (`tests` / `failures` / `errors` /
`skipped`), not from the console. Current baseline: **1420 JVM tests (379 intervalometer, 828 solar, horizon & pose, 495 night sky — `solar` and `nightsky` overlap on `domain.arframe`, `ar.scene` and the virtual places (`domain.location`, `data.location`), which is why the three do not add up — plus 31 in `docs`, which no scoped suite runs), 53
instrumented tests, 0 failures, 0 skips, lint 0 errors.** Anything less is a regression.

`run_tests.sh` filters by package: a new `domain/` package is in **no** suite until it is added to one.
`solar`: `domain.solar`, `domain.horizon`, `data.horizon`, `ar.*`, `domain.arframe`. `nightsky`: `domain.nightsky`,
`ar.scene`, `domain.arframe`. Both: `domain.location`, `data.location`. `caelis`: `service`, `overlay`,
`domain.stability`, `domain.studio`, `domain.cameramode`, `SettingsMappingTest` (ARCore consent keys) and the
repo-wide checks (`NetworkIsolationTest`, `WorkflowHardeningTest`, `ExportedComponentsTest`, `LogPrivacyTest`,
`ReleaseBuildTest`). `docs.*` runs only under `all`. Consent-off-means-zero-calls is proven in
`ar.pose.ArCoreSessionControllerTest`.

`scripts/README.md` documents the whole harness: the snapshot keys, why the accessibility list has to be
*cycled* rather than written, why the instrumented tests re-enable the service themselves, the debug
fake camera (`--ez unlabeled true` forces the coordinate path) and the broadcast entry points that start
a session from the shell.

## Layout and who owns what

| Package | Rule |
| --- | --- |
| `domain/` | Pure Kotlin, no Android imports. Everything here is unit-tested; keep it that way. |
| `domain/solar/` | Sun and Moon ephemeris (PSA), rise/set including terrain, golden hour, twilight, day trajectories. |
| `domain/horizon/` | Terrain horizon, no network: `.hgt` decoder, peaks (`HorizonLandmark`, `.peaks` codec, `LandmarkVisibility`), the ray-marched 1440-sample `HorizonProfile`, `HorizonRangeEstimator`, and the automatic alignment fit (`SkylineExtractor`, `SkylineMatcher`). |
| `domain/arframe/` | Geometry and decisions behind the Filament sky and the pose hand-over, no ARCore types: projection (`SkyProjector`, `HorizonMeshBuilder`, …), the camera picture's crop (`CameraBackgroundUv`), `PoseTimestampPolicy`, heading (`HeadingLock`, `HeadingFusion`), `PoseArbiter` (which tracker draws), `CameraOwnerPolicy` (which client owns the camera). |
| `domain/nightsky/` | Meeus GMST/LST, RA/Dec to Az/Alt, culling, star optics, planets, constellations, DSOs, meteor showers, `CelestialVisibilityCalculator`, search, `SkyNames`. |
| `domain/location/` | Virtual places: `SavedPlace` + codec, `IncomingPlaceParser` (text only, a short link is never followed), `PlaceSelectionPolicy`, and `ObserverPolicy`, the one decision of where the sky is computed from and what that allows. |
| `domain/stability/` | The "phone in hand, not on a tripod" check: `HandheldDetector` (gyroscope, 3 s window) and `HandheldPolicy`. |
| `domain/cameramode/` | Custom camera modes the user records over the camera app (`CustomCameraMode`, `RecordingPolicy`) and finding a recorded step on the live screen (`StepMatchPolicy`). |
| `domain/studio/` | Studio, which builds a video or a stacked photo from a session's photos: `SessionPick`, `OutputPlan`, `Stacks`, `DeflickerCurve`, `OutputName`. |
| `ar/` | Camera and sensors for AR: `OrientationTracker` (True North, calibration), `CameraFovCalculator`, `CameraPreview` (CameraX), `CameraFrameSource` (camera image to the GPU; `CameraBackgroundSink` is the test seam), `SolarLocationProvider` (GPS), `SkylineAligner` (takes a `CameraFrameGeometry`, so CameraX and ARCore frames go through the same fit). |
| `ar/pose/` | `ArCoreSessionController` is the only place a `com.google.ar.core.Session` is constructed, resumed or installed, behind per-call consent; ARCore types are imported here and nowhere else. The rest is ARCore-free: `PoseSource` (sensor or ARCore), `PoseHandoff`, `SkyPoseRig` (camera owner and the per-vsync decision), `ArCoreHost` behind the `ArFrameSource` seam. |
| `ar/scene/` | The Filament sky renderer of both AR screens: `SkySurface`, `NightSkyScene`, `SunArScene`, `CameraBackground`, the batches, marks (`SpriteAtlas`, `LabelBatch`, `GlyphBatch`), `TerrainRing`, `SkyPalette`. Materials live in `app/src/main/materials/`, compiled by `compileFilamentMaterials`. |
| `data/` | DataStore settings (`SettingsStore`, advanced), the ARCore and Geospatial consent pair (`ArCoreSettings`: both default off, Geospatial never on without ARCore), `SessionRepository`, `SessionHistoryStore`. |
| `data/horizon/` | `DemTileDownloader`, **the only file in the app that touches the network**; tile import, the mmap DEM and peak tile caches, the profile codec (v3 carries named peaks), `ProfileNamer`, and `HorizonRepository`, which orchestrates them. |
| `data/nightsky/` | FlatBuffers catalog accessors, hand-kept in step with `night_sky.fbs` and `data_pipeline/generate_catalog.py` (no `flatc` in the build); `SkyNamesResource` loads `res/raw*/sky_names.tsv` for the current locale. |
| `data/location/` | `SavedPlaceRepository`, a process singleton: places and selection in `filesDir/locations/` (out of the cloud backup), atomic writes. |
| `data/studio/`, `media/` | Studio's input (`MediaStoreFrames`, `FrameSource`, its settings) and its work (`VideoEncoder`, `StackRunner`, `OutputWriter`, `PhotoInfoReader`). |
| `service/` | The accessibility service owns the session. `SessionEngine` is the state machine, `ShutterDispatcher` is the only thing that taps, `CameraProfiles` is data, `RunStateStore` is the durable run. |
| `overlay/` | The floating panel and the calibration overlay. Timing/placement decisions live in `OverlayPolicy` and `PanelPlacement`, which are framework-free and unit-tested — put new decisions there, not in the view code. |
| `notify/` | The ongoing session notification (`SessionNotifications`, re-arms its own tick, must never post while unattached) and the terrain download progress notification (`TerrainNotifications`, its own channel and id). |
| `verify/` | The optional MediaStore check. It owns the question of *whose* row counts. |
| `monitor/` | `BatteryMonitor`, `StorageMonitor`, and `MotionMonitor` (the gyroscope behind the "phone in hand" warning, behind the `MotionSource` seam). |
| `ui/` | One activity (`MainActivity`), the Compose screens, Material 3 Expressive theme (`CaelisTheme`). Settings holds the ARCore and Geospatial switches and their disclosures; `rememberSkyPoseRig` wires a `SkyPoseRig` to an AR screen's lifecycle and consent; `PoseSourceChip` shows only after ARCore consent. Custom modes: `CustomModesScreen`, `CustomModeEditScreen`. |
| `ui/solar/`, `ui/nightsky/`, `ui/horizon/`, `ui/studio/` | Sun AR; Night Sky AR (`NightSkyGpuSky` is the GPU sky, `NightSkyRenderer` the CPU overlay and tap hit test); Offline terrain and `TerrainDebugOverlay` (there is no standalone Terrain AR screen); Studio. |
| `ui/location/` | The places UI shared by both AR screens: `PlacesSheet`, `PlacesButton`, `IncomingPlaceSheet`; the coordinate field is `ui/CoordinateInputField`, shared with Offline terrain. |
| `site/` (repository root) | The site at https://caelis-app.com: `template.html`, `strings.json`, `assets/`, built by `scripts/build_site.py` into untracked `site/dist/`, deployed by `pages.yml` from `main`. Screenshots are cropped so the top bar, which can carry coordinates, stays out. |

`ShutterAccessibilityService` marks its UI wiring with an `==== INTEGRATION POINT ====` block: those are
the only calls into the notification and the panel.

## Invariants that were bugs once

Each invariant below was found by review or on the device and is covered by a test. Do not undo them.
They are split by domain under `docs/invariants/` so this file stays within context-loading limits —
**read the relevant file(s) before editing code in that area**:

| When working on… | Read |
| --- | --- |
| `ar/`, `ar/pose/`, `ar/scene/`, `domain/arframe/`, `ui/solar/`, `ui/nightsky/` (camera, gestures), AR camera/FOV/compass/ARCore/Filament/gestures | `docs/invariants/ar-pose-and-camera.md` |
| `domain/horizon/`, `data/horizon/`, `domain/location/`, `data/location/`, `ui/horizon/`, `ui/location/`, GPS/DEM/peaks | `docs/invariants/horizon-and-places.md` |
| `domain/nightsky/`, `data/nightsky/`, `ui/nightsky/` | `docs/invariants/nightsky.md` |
| `service/`, `overlay/`, `domain/stability/`, `domain/cameramode/`, custom camera modes (`ui/CustomMode*`), `monitor/`, `notify/`, `verify/`, permissions | `docs/invariants/intervalometer-and-overlay.md` |
| Network isolation, manifest `<queries>` / backup, consent, signing/R8, dependency verification, `.github/workflows/`, `release-notes/` + release scripts, `site/privacy.json` | `docs/invariants/security-privacy-and-release.md` |

Studio (`domain/studio/`, `data/studio/`, `media/`, `ui/studio/`) has no invariants file yet. A new invariant goes
into the matching file, and a new area gets a file of its own plus a row here and in every agent's path-scoped rules that mirror this table (for Claude Code: `.claude/rules/`, which loads the matching file on its own).

## Conventions

- **Comments explain *why*, and especially why not.** Most comments in this codebase record a failure
  mode that was actually observed. If you change such code, update the comment to match; if you remove
  the guard, remove the comment and say what replaced it.
- **Release notes**: a pull request with a change a user will notice adds one line to every
  `release-notes/<locale>.txt` (one per store listing language, same line in the same place). Written for
  the user, not the code: what they now see or can do, no class names, no "fix(...)". Only add lines; an
  edited line that was already released goes out again as new, a deleted one is simply not sent. The
  unreleased lines of each language must fit in Play's 500 characters with their bullets; when they do
  not, merge them into fewer. The `release notes` CI job checks all of it.
- **Strings**: every user-visible string is a resource in English (`values/`) and in every shipped
  language: Czech, Slovak, Polish, German (`values-cs/`, `-sk/`, `-pl/`, `-de/`; there is no `-de-rAT`,
  nothing in the strings differs for Austria). Countable nouns are `<plurals>` — cs/sk/pl need `one` /
  `few` / `many` / `other`, de `one` / `other` — and the quantity argument for "x of y" is the **total**,
  not the running count. Keep a translation about as long as the English or Czech one: the overlay
  panel and the navigation bar have no room (`OverlayPanelLayoutTest` lays the panel out in every
  language). `TranslationParityTest` pins keys, plural forms, format arguments, debug strings, sky
  names for every language, and one store listing per language. Adding a language is adding files, and
  that test lists what is still missing; the store listing comes in a PR of its own (see "Adding a
  language" in `docs/DEVELOPMENT.md`). Never branch on the language in code: night-sky names live in
  `res/raw*/sky_names.tsv` (see `docs/invariants/nightsky.md`).
- **Compose**: read colour, shape, type and motion off the theme (`MaterialTheme.*`, `ExpressiveMotion`,
  `ExpressiveType`). Inside a card use `LocalContentColor` rather than naming a colour role, unless the
  colour carries meaning (an error really is `colorScheme.error`). Icon-only controls always carry a
  content description; touch targets are at least 48dp; no state is signalled by colour alone.
- **Tests**: a new decision that can be expressed as a pure function goes in `domain/` or a policy object
  and gets a JVM test. Device behaviour gets an instrumented test that fails loudly rather than skipping.

## Style of work

- Do the whole task and report what actually happened, including what failed and what you left out.
- When a subagent or another agent reports success, verify it — several "green" reports in this repo's history were not.
- Keep the device restored at the end of every session, and say so with the values, not with a claim.
