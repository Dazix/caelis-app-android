# Night Sky AR Invariants

Invariants that were bugs once in `domain/nightsky/`, `data/nightsky/`, and `ui/nightsky/`. Do not undo them.

- **Constellation and asterism names clear each other.** Asterisms sit inside constellations, and
  printed at their centroids "Orion's Belt" and the "Winter Hexagon" landed on other names and none of
  them could be read. `LabelDeclutter` places them in priority order (the selection, which never moves,
  then constellations, then asterisms): a taken spot moves the name one line down, then one line up,
  and only then leaves it out of the frame. A moved or hidden name goes back only once its own spot is
  free by 4 dp, or hand tremor swaps it every frame. A name off screen or behind the camera is listed at
  its own spot without a check, so a pan over a settled sky still uploads nothing.
- **Planetarium mode memorizes and restores prior Milky Way state.** Turning planetarium mode on (the
  camera picture behind the sky, opaque fill until the first image) turns off the Milky Way, which
  would cover the picture, and turning it off restores the Milky Way to its previous state unless
  explicitly changed by the user.
- **Celestial hit-testing scores both brightness and proximity.** In dense star fields, Euclidean distance
  alone selects faint background stars over prominent navigation stars. `StarHitTester` combines
  normalized distance and magnitude weights with a disambiguation popup for close candidate targets.
  A constellation or asterism name is selected at once only when the tap is on its drawn text (the box
  the last frame listed, no planet there); a tap merely inside a name's wide hit area puts every such
  name in the popup beside the bodies. The name used to win outright, and a star beside it, or an
  asterism inside its constellation's area, could not be picked.
- **Local date override in celestial detail sheet must not alter global AR time or trigger render loop allocations.**
  `CelestialDetailBottomSheet` calculates visibility asynchronously for the chosen date via `CelestialVisibilityCalculator`
  using an isolated local `Instant`, leaving `NightSkyArViewModel.timeState` and the 60 FPS render loop untouched.
- **DSO and constellation artwork are 3D quads, glyphs are overlay.** Photographs are textured quads on
  the sky sphere at their catalogue RA/Dec corners (perspective comes from the GPU, north from the
  celestial frame); where no photograph is on screen the overlay draws the vector glyph instead.
- **Virtual Clock time scrubber preserves stable layout during drag.** The timeline scrubber provides continuous
  $\pm 12\,\text{h}$ simulation without resizing bottom bar containers or triggering recomposition jitter.
- **Night-sky names live in `res/raw/sky_names.tsv` (English) and `res/raw-<language>/`, never in the
  catalog or the code.** `catalog.bin` carries ids and English only (`Constellation.id`, Messier number,
  shower id, IAU code on a star, English body type; the old `localized_name` slots are deprecated and
  empty); `SkyNames` looks a name up by key and falls back to the English the caller passes, and
  `SkyNamesResource` loads the file Android resolves for the current locale. There is no `isCzech`
  branch anywhere: a language check in code is how Czech once leaked into the English UI. A language
  split delivers only the user's own file. Peak names (`HorizonLandmark`) are data, not resources: the
  v2 peak tiles carry each app language OSM has (`name:cs/de/en/pl/sk`) and a Latin spelling (`Latn`: OSM's own
  tags first, else `data_pipeline/transliterate.py`, never for Japanese kanji, Arabic or Hebrew) for a
  local name in another script; `LandmarkNames.pick` chooses.
  A new app language goes into `LANGUAGES` in `generate_peaks.py` and the tiles are regenerated under the
  same tag; the format does not change.
- **A configuration change keeps the view; entering the screen does not.** Changing the app's language,
  the theme, rotating the phone or resizing the window rebuilds the screen under the same view model;
  `NightSkyArScreen` then stops the sensors with `keepView` (`Activity.isChangingConfigurations`) and
  `ViewRestorePolicy` keeps a pan and manual mode at the next start. Every other entry returns to the
  phone's direction and keeps only the calibration, as before. Dropping the view on a rebuild threw the
  sky back to where the phone pointed at every language switch (store screenshots) and every turn of
  the phone (`ViewRestorePolicyTest`).
