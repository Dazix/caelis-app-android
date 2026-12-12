# Security, Privacy, Network Isolation & Release CI Invariants

Invariants that were bugs once covering network isolation, manifest queries, cloud backup, consent, signing, R8, dependency verification, and GitHub workflows. Do not undo them.

- **Exactly two files in `app/src/main` may touch the network: `data/horizon/DemTileDownloader.kt` and
  `data/forecast/ForecastClient.kt`.** `NetworkIsolationTest` walks the sources, lists exactly these two
  and fails the build on a third; it also checks that each consults its consent and that
  `ForecastClient` builds no URL of its own (`ForecastRequest` does, see `docs/invariants/forecast.md`).
  The app used to prove "nothing leaves the device" through the *absence* of `INTERNET`; that permission
  is `normal`, so once declared it cannot be withheld or revoked, and the guarantee is now the source's
  to keep. The terrain downloader sends a tile name, the Open-Meteo/NOAA forecast client sends the
  chosen place's position (a saved place as entered, four decimals; "My location" only rounded to 0.1°, about 10 km, from approximate location permission; the viewpoint height is never sent) plus derived points 30 and 80 km toward sunrise and sunset and 7 km around it (rounded, to
  Open-Meteo), and nothing about the user to NOAA SWPC; both servers see the IP address like any website.
  The second file was added by the owner's explicit decision for the forecast, behind its own consent. Play Data safety must declare approximate location shared with a third party for app functionality; keep it in step when what is sent changes.
  Do not add a third network caller, an analytics SDK, or an HTTP client dependency without deciding,
  out loud, to give the remaining guarantee up. **That guarantee covers this app's own code only.**
  The optional ARCore integration (below) puts Google Play Services for AR, which this repository cannot
  inspect, inside an AR session; what *it* sends is not covered by `NetworkIsolationTest` and the
  README says so in as many words. What the test does pin is the part the app controls: the two socket
  files, the one file that may start ARCore, consent in front of each, and the exact permission set (the
  ARCore library adds none). Do not word a README line, a string or a comment as "nothing leaves the
  device" without the ARCore qualifier, nor as "the terrain download is the only network use".
- **The app sees only the packages it can target.** `<queries>` in the manifest (launcher, the two
  camera intents, `com.google.ar.core`) replaces `QUERY_ALL_PACKAGES`, which was declared behind a
  `tools:ignore`. `NetworkIsolationTest` pins both. A new package lookup by name needs its own
  `<package>` entry, or it silently finds nothing.
- **The cloud backup takes no location history.** `filesDir/horizons/` is named after where the user
  stood; `data_extraction_rules.xml` keeps it, `locations/` (the saved virtual places), `dem_offline/`
  (over Auto Backup's 25 MB, which would stop the whole backup), `debug/` and the live run out of it. A
  new file holding a position goes on that list. The forecast cache (`cacheDir/forecast/`, file names a
  hash of the rounded points) is cache, which Auto Backup never takes, so it needs no rule.
- **The deploy workflow never interpolates `${{ }}` into a `run:` script, third-party actions are
  pinned to a commit and `pip install` to exact versions.** The jobs hold the Play key; a release body
  pasted into bash would run as a command next to it, and a moved tag or a fresh package release would
  run someone else's code there. `WorkflowHardeningTest` pins all three.
- **Release notes are computed from git, never committed by the pipeline.** `scripts/release_notes.py`
  sends the lines of `release-notes/<locale>.txt` added since the latest GitHub release (the API's
  `releases/latest`, which skips pre-releases); production promotes beta's notes and the release body is
  not sent. A job that commits would need `contents: write` next to the Play key, letting a compromised
  build dependency push to `main` or move a tag, and its commit would land after the tag it describes.
  The `release notes` check is not a required status check (the owner merges past the ruleset, below),
  so a red check does not block a merge; the deploy stops before the upload instead. Only a 404 means
  "no release yet":
  any other failure to read the latest release fails the run, because guessing would send every line ever
  written.
- **`main` and `internal` change only through a pull request the owner merges.** The repository is
  public; the ruleset "protect main and internal" forbids deleting either branch, force pushes and
  direct pushes, and asks for one approving review. GitHub does not let an author approve their own pull
  request and every pull request here is opened from the owner's account, so the owner (admin role) may
  bypass the review, in pull requests only: merging is the approval, and a direct push, an agent's
  included, is refused. `internal` is advanced by a pull request from `main`, no longer by a push. Workflow
  runs from a fork wait for the owner's approval (all external contributors), and forks never see a
  secret: the deploy runs only on push and release.
- **Deleting the `INTERNET` line from the manifest must keep working.** It is a documented way to
  build from source without a network. `NetworkAvailability.hasInternetPermission()` is how the UI
  finds out at runtime; never gate that on a build flag, which would drift from the manifest.
- **Consent is read per call, never captured.** `DemTileDownloader` and `ForecastClient` each take a
  `suspend () -> Boolean` and evaluate it on every download (the terrain consent and the forecast's own
  `forecast_network_consent` are separate), so revoking consent in settings takes effect immediately
  rather than at the next process start.
- **A release is signed with the release key or not built.** Without the four `SIGNING_*` variables
  `checkReleaseSigning` fails `packageRelease` and `packageReleaseBundle`; the build once fell back to
  the debug key silently. Release unit tests and lint do not depend on it.
- **The release is shrunk by R8, and the mapping goes to Play with every upload.** `app/proguard-rules.pro`
  adds no keeps because nothing in `app/src/main` uses reflection; a new `Class.forName`, reflective
  member lookup or JNI callback into app code needs a keep there, with the reason. Resources found by
  name (`Resources.getIdentifier`: the `art_`, `dso_` and `planet_` drawables) are invisible to the
  resource shrinker and are kept by `res/raw/keep.xml`; a new family found that way goes on that list.
  `ReleaseBuildTest` pins both. A JVM test cannot run R8: a change in this area is checked by installing
  a minified build on the device, beside the debug one under an `applicationIdSuffix`, and going
  through every screen, the Filament and FlatBuffers ones above all.
- **The mapsforge renderer (user `.map` files) is checked against R8 by build, not yet by device.**
  `assembleRelease` with the new code (mapsforge 0.25.0, androidsvg) ran R8 with no missing-class
  warning and no rule was needed, so `proguard-rules.pro` and `keep.xml` stay unchanged. The mapping
  holds the `org.mapsforge`, `UserMapLayer` and `UserMapStore` entries, and the APK carries the default
  theme (`assets/mapsforge/default.xml`) and the SVG symbols and patterns the theme names, which
  androidsvg reads as assets. Still owed before a release: install the minified build beside the debug
  one, add a `.map` file and see the map drawn; a JVM test cannot run R8. If that shows an empty map,
  the fix is a keep with the reason, here and in `proguard-rules.pro`.
- **A release log does not say where the user is.** A tile name is a 1° square around them, a profile
  file is named after the spot, and an exception's message carries either. `data/horizon/TileLog.kt`
  (`logName()`, `regionLogName()`, `inDebug()`, `logClass`) names them in debug builds only.
  `LogPrivacyTest` fails on a log line that names a key, a coordinate or a raw terrain throwable.
- **The Gradle wrapper pins its distribution's SHA-256.** `./gradlew wrapper --gradle-version X` drops
  `distributionSha256Sum` unless `--gradle-distribution-sha256-sum` is passed; `WorkflowHardeningTest`
  catches it.
- **Every Gradle dependency is checked against `gradle/verification-metadata.xml`.** A library, plugin or
  tool jar whose SHA-256 is not listed fails the build; only IDE sources and javadoc are trusted
  unchecked. After a version change in `libs.versions.toml`, or a new AGP / Kotlin / Gradle, regenerate it
  from every task CI and the deploy run, the release included (it needs the `SIGNING_*` variables, a
  throwaway keystore will do):
  `./gradlew --write-verification-metadata sha256 :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug :app:bundleRelease`,
  then read the diff: a new hash for a version that did not change is the attack this exists for. Entries
  are added, never removed, so prune old versions now and then by regenerating from an empty file.
- **The deploy's Python is hash-locked, dependencies included.** `scripts/requirements-promote.in` lists
  what `promote_release.py` imports; `scripts/requirements-promote.txt` is its closure from
  `uv pip compile --generate-hashes --exclude-newer <a week back>` (the command is in the `.in`), and the
  job installs it with `--require-hashes`. `WorkflowHardeningTest` refuses any other `pip install`.
- **No exported receiver or service is open to every app.** The accessibility service is bound by the
  system alone; the debug `DebugSessionReceiver` requires `DUMP`, which only the shell holds.
  `ExportedComponentsTest` pins both. Anything that can start a session lets its caller tap through
  the accessibility service.
