# Terrain Horizon, Landmarks, GPS & Virtual Places Invariants

Invariants that were bugs once in `domain/horizon/`, `data/horizon/`, `domain/location/`, `data/location/`, `ui/horizon/`, and `ui/location/`. Do not undo them.

- **A virtual place is an observer, never a calibration.** `ObserverPolicy` decides it once: the sky,
  the trajectories, LST, visibility and the terrain profile are computed for the place, a profile is
  asked for without a GPS fix (the place is exact), and every time is shown in the place's own zone
  (stored with it; Android cannot tell a zone from a coordinate offline). The camera is off (CameraX
  unbound, the rig parks ARCore, `NightSkyCameraPolicy` says no even in planetarium mode): its picture
  shows this street under that skyline. Sun AR draws `virtual_backdrop.mat` and the place's terrain filled
  below its ridge instead. The backdrop is sky in every direction and the fill is the only ground: a
  backdrop with its own ground below 0° painted the band between 0° and a summit's lower ridge (Praděd)
  as land (`SkyMaterialSourceTest`). Automatic alignment, nudges, drag-calibration and the calibration reset are
  disabled in both screens (shown greyed with the reason, not hidden) and refused by the view models; Night
  Sky's bottom reset button then only ends a pan and keeps the stored correction, and Sun AR's drag pans
  instead of calibrating, the same way. There is no real
  skyline or sky to align against, and a correction stored then would be wrong at home. Magnetic
  declination and night vision stay on the GPS position: they belong to the phone and the eyes holding it.
- **One horizon profile, so the screen in front asks for its own.** `HorizonRepository` holds a single
  profile; with the selection not synced, Sun AR may show a place while Night Sky shows GPS. Each view
  model filters the shared profile by `ObserverPolicy.profileBelongsTo` (a foreign skyline is null, never
  drawn) and `startSensors` asks for its own profile again (stored, so instant). While the screen is
  open it asks again only when `ObserverPolicy.profileRequestKey` changes (the place, the position
  rounded as the repository rounds it), then debounced. A debounce on the raw observer never fired
  under GPS: fused, GPS and network each report every second, and leaving a place for GPS showed no
  skyline until the screen was entered again.
- **Peak names have their own source, and it is pinned.** `DemTileDownloader.downloadLandmarks` fetches
  `https://raw.githubusercontent.com/Dazix/caelis-landmarks/v2/tiles/N50/N50E015.peaks` — the public
  data repository (built by `data_pipeline/generate_peaks.py` from mapsforge POI extracts of OpenStreetMap),
  never the app repository, never a branch. A change of file format is a new tag **and** a new
  constant in the code. `v1` (Czech and English in fixed slots) is frozen; the codec refuses it, so a v1
  tile left in the cache is deleted and fetched again from `v2`. The request carries the tile name and nothing else, behind the same per-call
  consent as terrain; it is the same file, so `NetworkIsolationTest` is unchanged. The pipeline writes an
  empty file for every tile of a region it covers, which is why a 404 means "not covered" and not "no
  peaks". OSM data is ODbL: the attribution in Settings (`horizon_attribution_body`) is a licence
  condition, keep it when the screen changes.
- **A peak is drawn only on the ridge.** `LandmarkVisibility.select` keeps a summit only when its apparent
  altitude (Earth curvature and refraction as in `HorizonProfileCalculator`, same effective radius) reaches
  the profile at its azimuth within a tolerance that is a *height*, and that ridge has a top within half a
  degree. A peak behind a nearer hill, or a slope or saddle that happens to lie on the line, is not
  labelled: a label on a mountain the user cannot see is worse than none. Do not loosen it to get more
  names; thin the result instead.
- **A peak's tick stands on the drawn top, not on the summit's own bearing.** The skyline is drawn
  through its 0.25° samples, and an OSM summit node is not the elevation model's highest post: at its
  own bearing and altitude the tick stood up to half a degree beside the drawn top, a few pixels off
  the hill (Ještěd on a Pixel 10 Pro). The renderers draw `HorizonProfile.drawnLandmarks`, which
  `LandmarkVisibility.pinToSkyline` moves onto the nearest top sample within the same half degree
  `select` demands; the stored landmark keeps the summit's real bearing and altitude, and pinning at
  draw time covers profiles stored before the rule.
- **Landmark failure never fails a profile.** The skyline is stored and shown first; `ProfileNamer` adds
  names afterwards and rewrites the profile atomically. No network, no consent, a 404, a server error, a
  corrupt tile or a full disk all end as "not resolved yet" (`HorizonProfile.landmarksResolved`), never as
  an exception, and a stored profile without names gets them later from the peak tiles alone, without the
  DEM. The retry is not only at the first resolve: a repeated `ensureProfile` for the same spot (screen
  entry, a consent change) names a shown unresolved profile again (`HorizonRepository.retryNames`,
  `ProfileNamer.needsNames`: not while a naming job runs, at most every 30 s, because a failed attempt
  costs a connection timeout). The names live with the profile (`filesDir/horizons/`, codec v4; v3, named
  in Czech and English only, is read as unresolved and named again from the tiles, and v2 is still
  read); the peak tiles in `cacheDir/landmarks/` are cache, like the elevation tiles. An offline region
  prefetches its peak tiles into that cache and names no profile, so names for a region are best effort:
  Android may reclaim the tiles, and the profile is then named from the network when the user is there.
- **Peak labels are atlas sprites and cost nothing per frame.** `LandmarkMarks` bakes each "Name · 1603 m"
  and one shared tick into a `SpriteAtlas` only when the list, the language, the colour (night vision tints
  it in Night Sky), the density or the font scale change, and a frame only lists them. Both stand on the
  local vertical, not on the screen's up (`label.mat`'s align path, `LabelBatch.add(alignToHorizon)`): the
  tick rises from the summit perpendicular to the horizon and the name starts at its top, 60° counter-clockwise
  from the horizon, so a roll of the phone turns the label with the ridge; held screen-upright, it swung
  against the skyline. The text is drawn level and turned on the GPU, never baked at an angle (several times
  the atlas area per name). The clearance lays the turned box out with `TiltedLabel`, the shader's CPU twin,
  from the same projector; peak names are compared with each other as parallel boxes, not by their
  axis-aligned bounds, which would drop every other name. They yield to what
  has priority (`MarkClearance`): Sun AR reserves its badges and the bubbles it drew first. A badge's pill
  lies on its own arc, on the stretch below the horizon (before the dot at a rise, after it at a set,
  `BadgeOnArc`): that stretch is the faint one and nothing else needs it, and a pill searching for a free
  spot beside the arc drifted off it whenever the phone turned. Night Sky
  reserves nothing, and draws its peak names *under* the constellation artwork and lines
  (`NightSkyScene.PEAK_LABEL_PRIORITY` = CELESTIAL, blended before the artwork's `ART_BLEND_ORDER`;
  `NightSkyLayerOrderTest`): on top, a name on the ridge drew the eye away from a figure standing there.
  The other marks print over them. Translucent drawings (35 % by default) still let a name through at
  nearly full strength, so a name lying on a shown drawing's paint is also faded to 30 % (`LandmarkMarks.cover`, asked at
  9 points along the name, answered by `NightSkyScene.covers` from a 32x32 alpha mask of the picture through
  `ArtCoverage`; the quad's rectangle faded names beside a figure, in its picture's empty corner). Night Sky passes font scale 1f on purpose, as every other
  name on that screen is a fixed pixel size; Sun AR scales all of its marks with the real one. A name
  longer than 260 dp (or 60 % of the atlas) is ellipsized, never dropped by a full page. The per-screen
  switches (`peakNamesInSunAr`, `peakNamesInNightSky`) work only while the terrain is on.
- **A device that cannot receive satellites does not wait for them.** A Pixel Tablet has no GPS
  receiver, and the satellite-only rule left it on "Waiting for GPS signal…" for two minutes, then
  reported the location as failed with a Wi-Fi position already in hand. `SolarLocationProvider.satellitesAvailable()` (the
  `FEATURE_LOCATION_GPS` feature *and* the GPS provider on) picks the rules in `LocationFixPolicy`:
  with satellites, GPS/fused within 100 m and a minute, waited for up to 2 min; without, a network
  position within 500 m and 10 min, waited for 15 s, shown as approximate ("≈") and reported as
  "Determining location" rather than GPS. Location switched off fails at once. Do not loosen the
  satellite rule to match: a network position on a phone is what moved near ridges.
- **A profile is never computed without the tile the observer is standing in.** Without it every ray
  runs out of data inside two kilometres, gives up, and the profile comes back as a flat ring at the
  geometric dip — which renders exactly like a real skyline. `HorizonRepository` treats that one tile
  as mandatory and `HorizonProfile.coveredSamples` counts how many azimuths were actually backed by
  data; below `MIN_USABLE_SAMPLES` the profile is refused rather than drawn. This was a real device
  bug, caused by the next invariant.
- **`DemTileCache.store` must not trim, and `trim` must never evict the working set.** The cap was
  once smaller than a single 60 km working set and trimming ran after every tile, so tile three was
  reclaimed while tile five was still downloading. Reclaiming space from tiles the current run needs
  does not save a download; it corrupts the answer.
- **`HorizonRepository` is a process singleton**, like `SessionRepository`. Three screens read the
  same state; one instance per view model meant the same 26 MB download started twice and two
  coroutines drove one progress notification. Its scope outlives every view model on purpose — a
  download has to survive leaving the screen that started it.
- **Shared horizon settings live in the app's Settings, not on an AR screen.** Radius, download and
  cache are shared by both AR screens; each AR screen keeps only its own show/hide switch. The one
  exception is the **height above terrain**: it describes where the user stands right now (a roof, a
  lookout tower), so it is set in either AR screen's sheet, shared by both, held by `HorizonRepository`
  for the process and never stored (`horizon_eye_height_cm` is removed on the next save). A stored
  tower height would skew the next day's horizon unseen; a chip shows it while it is not 1.6 m. The
  sheet commits it on close, not per step, because each value is a profile computation.
- **No terrain run starts unseen above the user's limit.** Before any tile is fetched,
  `HorizonRepository` asks each missing tile's size with a HEAD request (`DemTileDownloader.contentLength`,
  same file, same per-call consent, never on a metered network with Wi-Fi only on) and `DownloadGate`
  decides: Never refuses, On demand always waits for a tap, Automatic proceeds only while the run's
  bytes — including the observer's tile an automatic radius fetched first — stay within
  `confirmAboveMb`; an unannounced size counts as over, unless the user set the limit to unlimited. Waiting is `HorizonState.AwaitingConfirmation`,
  offered on the AR screens and in Settings, never in a notification; a repeated `ensureProfile` for the
  same request does not probe again. `Downloading` counts the whole run, not one tile.
- **The terrain profile is the artefact; the elevation tiles are cache.** Profiles live in
  `filesDir/horizons/` (5.8 kB each) and are what makes the layer work with no signal. Tiles live in
  `cacheDir/dem/` (up to 26 MB each) and Android may reclaim them at any time. Never move a tile into
  `filesDir`, and never make a drawn horizon depend on one still being there.
- **A 3 arcsecond tile lives in `cacheDir/dem3/`, never in `dem/` or `dem_offline/`.** With compact tiles on
  (`DebugPreferences.compactDemTiles`), a skyline takes terrain beyond 10 km in every third post
  (`DemResolutionPolicy`). The offline map counts everything in `cacheDir/dem/` as on the device and a region
  promotes it into `dem_offline/` for good, where a coarse tile would pass every length check and stand in for
  the ground under the observer. A coarse tile answers only a coarse request, a full one answers both, and
  storing the full one deletes the coarse. Offline regions ask for full tiles only.
- **Without a connection a coarse neighbour stands in for a full one, for the screen only.** Walking within
  10 km of a tile held only in `dem3/` needs it in full; when it cannot be fetched (`NETWORK`, `METERED`), the
  coarse one is used (at most 0.26 degrees off) instead of showing no horizon. Never for the observer's own
  tile, where the error was 5 to 16 degrees. The profile is not stored, by naming either, or the full tile
  would never be asked for again; `ensureProfile` retries once connected, at most every 30 s.
- **Where a tile comes from is decided before the download, by `DemTileSource`.** The app's own host
  (`dem.caelis-app.com`) has a part of the world and leaves out tiles it could not make smaller, so a 404 is a
  normal answer and means Skadi, which only has full tiles. A coarse request can thus bring a full tile: it is
  stored under what arrived (`DemTileOffer.resolution`), and its size is what the user is asked about. A host
  that does not answer is Skadi's too, asked once per run (a 15 s timeout before every tile of a region would
  be minutes) and never remembered. One that announces a tile and then fails to deliver it (a damaged file)
  loses the rest of the run to Skadi, through `DownloadGate` again, because Skadi's files are larger; without
  that every retry met the same file. A refused consent is not a host that is down: it goes straight out.
- **Switching the tile source drops the stored profiles, after the running ones have ended.**
  `HorizonRepository.onDemSourceChanged` joins the cancelled jobs before the final clean-up: writing a finished profile is not
  interrupted by a cancellation, and one landing after the clean-up would be served as the new source's.
- **A tile is stored atomically or not at all.** `DemTileCache.store` writes to a `.part` file of its
  own per call (`createTempFile`, as `LandmarkTileCache`; a shared `<name>.part` let a download and an
  import of one tile truncate each other) and renames only after the length is checked against
  `HgtTile.isPlausibleGridLength`. A truncated transfer is still a mappable blob that would invent a
  skyline out of whatever the missing rows decoded to. `trim` and `clear` leave a `.part` written to in
  the last 10 minutes alone; older ones are crash leftovers and are swept. `OfflineTerrainDownloader`
  follows the same rules in `dem_offline/`, which Android never reclaims, and promotes a cached tile by
  rename or by a copy through a temporary file, never by writing into the final name.
- **A tile is never written past `HgtTile.MAX_GRID_BYTES`.** Download and hand import inflate gzip
  straight to disk through `BoundedOutputStream`, which throws at 3601² × 2 bytes. A gzip stream inflates
  without bound, and a length check after the write cannot stop a few kilobytes from filling the storage.
- **A void DEM sample is `null`, never 0 m.** `-32768` marks "no measurement", and those sit in steep
  valleys and on glaciers — exactly where a sea-level reading would invent a horizon dip. The
  calculator skips them; `blendCorners` renormalises around them.
- **Observer height comes from the DEM plus eye height, not from `Location.altitude`.** A phone's GPS
  altitude is routinely tens of metres out, which tilts the entire skyline visibly. The DEM value is
  the same surface the ray march measures against.
- **Terrain crossings are compared against the *apparent* elevation.** The profile already has
  refraction folded into an enlarged Earth radius ($R/(1-k)$, $k = 0.13$); comparing the geometric
  elevation would count it once on one side and not the other.
- **Terrain download notifications use `IMPORTANCE_DEFAULT` with muted sound and vibration.**
  Android's `IMPORTANCE_LOW` categorises notifications into the Silent section, where Android
  SystemUI suppresses the status bar icon by default. `IMPORTANCE_DEFAULT` with `setSound(null, null)`
  and `enableVibration(false)` guarantees visibility in the status bar next to the clock while keeping
  the download and compute operations completely silent.
- **An offline circle is the tiles it intersects, not its bounding box.** `TileSelection.Circle` keeps a
  1-degree tile only when the tile's nearest point to the centre lies within the radius (great-circle); the
  old `tilesFor` took the box around the circle and downloaded the corners the circle never touches,
  26 MB each on disk. Longitude wraps in `DemTileKey`, so a circle or a painted selection across 180
  degrees works. A region already stored is never recomputed: `requiredTiles` is authoritative, its tiles
  are on disk and deleting a region counts what other regions still share.
- **The size estimate is three numbers, each from its own source.** The network figure is shown as
  approximate ("≈"): tiles missing from `dem_offline/` and the cache times the average compressed size
  (`AVERAGE_COMPRESSED_TILE_BYTES`, measured from `Content-Length` over varied terrain: 2.8 to 17.4 MB;
  one flat 1201-sample size under-stated mountains up to six times). The exact figure comes only in the
  confirm dialog, from `DemTileDownloader.contentLength` (HEAD, same file, consent per call); when HEAD
  gives no length the dialog keeps the "≈" estimate and asks for nothing more. Disk is tiles x the 1
  arc-second grid (3601 x 3601 x 2 bytes), shown only in that dialog and checked against free space; a
  selection that does not fit is refused with the reason. The dialog always appears, and `DownloadGate`
  and `confirmAboveMb` do not apply to it: starting the download is the user's explicit act.
- **Sea tiles are not removed from a selection.** They download (HTTP 200, a full grid of zeros, 0.16 MB
  compressed) and take 26 MB on disk, but a coastal profile needs them: a ray with no data ends and a
  profile under `MIN_USABLE_SAMPLES` is refused. Do not "optimise" them away.
- **The built-in map never touches the network.** `basemap.bin` (Natural Earth, public domain) is an app
  resource drawn with Compose Canvas in Web Mercator (`domain/map/WebMercator`); there is no tile source
  of any kind and `NetworkIsolationTest` still lists exactly two network files. A map feature that needs a download is a third network caller and needs the decision
  that rule asks for. Place names on it are data from the file (per app language from Wikidata labels,
  pinned in `data_pipeline/basemap_place_names.tsv`, chosen by `LandmarkNames.pick`), never a language
  check in code. The map stops at +-85 degrees, where Web Mercator ends.
- **"Already on the device" is `dem_offline/` plus `cacheDir/dem/`, and both views count it alike.** The
  hatching on the map and the bottom bar's "nothing to download" cover both: neither is downloaded again.
  The estimate keeps them apart where it matters: a tile only in the cache costs no network but new disk
  (it is promoted into `dem_offline/`), because Android may reclaim the cache. Hatching `dem_offline/`
  alone left cached tiles looking like new ones while the bar said everything was on the device.
- **The map reacts to a tap in the same frame.** There is no double tap (zoom is a pinch): telling one
  from a tap held every tap back ~300 ms, and undoing the first tap of a double tap flashed the tile. A tap
  is drawn from the picker's local draft and reaches the ViewModel a frame later (its update recomposes
  the app, 22 ms on a Pixel 7 Pro). The built-in map is drawn into an offscreen layer and only moved while
  panning (`BasemapLayerPolicy`): filling the land path every frame cost 27 ms a pan frame and 46 ms a tap.
- **A press that starts in the back-gesture zone never selects.** When the system takes the back swipe,
  the app sees the press end without movement, like a tap, and the swipe toggled the tile under the
  finger. A press within 28 dp of a side edge (`SystemGestureZone`, as on the AR screens) does not tap,
  paint or grab the radius handle; a pan or a pinch from there still works.
- **The picker has no background of the user's own map files.** mapsforge `.map` files (e.g. from c:geo)
  were built and taken out again by the owner's decision (2026-12-12) after trying them on the phone: the
  library's light theme does not sit on the dark built-in map (a bright rectangle, or with the
  background removed, pale fragments with holes; a colour inversion helped but still did not fit), and
  switching the app's theme left the map blank. Bringing it back needs a dark render theme made for
  this screen, not a filter over the light one.
