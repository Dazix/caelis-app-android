# AR, Pose, Camera & Filament Invariants

Invariants that were bugs once in `ar/`, `ar/pose/`, `ar/scene/`, `domain/arframe/`, `ui/solar/`, and AR gestures/rendering. Do not undo them.

- **Disable OIS and EIS on CameraX preview and analysis during AR tracking.** Optical stabilization
  physically shifts the lens and video stabilization distorts the frame, desynchronizing the camera feed
  from the device's IMU data. `Camera2Interop` forces `CONTROL_VIDEO_STABILIZATION_MODE = OFF` and
  `LENS_OPTICAL_STABILIZATION_MODE = OFF`.
- **The AR camera runs at a fixed 30 fps.** The overlay is drawn with the pose of the image it is
  composited with (below), so it moves once per camera image and the camera's frame rate is the
  overlay's. CameraX's default AE range on a Pixel 7 Pro is [15, 30], and auto-exposure used all of it:
  in a lit room 30-40 ms exposures at ISO 762 averaged 15.1 fps, wandering up to 25, and the paths and
  skyline stepped unevenly where a virtual place (no camera, live pose) moved smoothly.
  `CameraFrameRatePolicy` asks for [30, 30] (else the listed range ending at 30 with the highest floor,
  else the default) on the preview and the analysis alike; a noisier picture at dusk is the price.
  Not 60: tried, the camera delivered 58.9 fps on a 120 Hz display and a pan looked jerkier than at
  30, with half the exposure again.
- **The AR camera is focused at infinity, not by continuous autofocus.** Everything drawn is far away;
  `CONTINUOUS_PICTURE` hunts in fog, haze and backlight, and a Pixel lens changes magnification as it
  focuses, so the photographed skyline swelled under a still overlay. Above a sea of fog the skyline
  twitched sideways only where it was faint; on a featureless table the AF had run to its closest
  distance. `CameraFocusPolicy`: `CONTROL_AF_MODE_OFF` + `LENS_FOCUS_DISTANCE` 0 on preview and analysis
  alike, only when `LENS_INFO_MINIMUM_FOCUS_DISTANCE` is above 0 (a fixed-focus camera keeps its default).
- **Camera frame orientation must use timestamp-interpolated sensor readings (SLERP).** Camera frames
  arrive tens of milliseconds after exposure; using the latest live sensor matrix causes drift during
  camera rotation. `SensorTimestampRingBuffer` + `QuaternionSlerp` queries orientation at the exact
  `imageInfo.timestamp`.
- **AR world-to-device mapping is $R^T$ (Transpose).** Android's `SensorManager` rotation matrix $R$
  maps device vectors to world coordinates ($V_{\text{world}} = R \cdot V_{\text{dev}}$). Transforming
  world points (sun, horizon, celestial grid) onto the camera viewport requires the orthogonal inverse
  $V_{\text{dev}} = R^T \cdot V_{\text{world}}$. Direct row multiplication inverts camera motion and
  breaks spatial locking.
- **World frame rotation is pre-multiplied.** True-North magnetic declination and user calibration
  rotate the ENU world frame around world $Z$ (Up): $R_{\text{true}} = R_z(\text{declination} + \text{offset}) \cdot R_{\text{sensor}}$.
  The back camera optical axis in true world coordinates is $[-R_{\text{true}}[2], -R_{\text{true}}[6], -R_{\text{true}}[10]]^T$.
- **AR FOV must account for viewfinder aspect crop.** CameraX `FILL_CENTER` crops the sensor frame to
  fit tall screens (20:9, 19.5:9), altering the horizontal FOV:
  $\text{cropRatio} = \text{viewportAspect} / \text{sensorAspect}$,
  $\text{effectiveFovH} = 2 \arctan(\tan(\text{rawFovH} / 2) \cdot \text{cropRatio})$.
- **The AR FOV is measured from the stream, not derived from the lens.** `SENSOR_INFO_PHYSICAL_SIZE`
  describes the whole pixel array; what reaches the screen is a `SCALER_CROP_REGION` inside the
  active array, at the resolution CameraX chose, scaled by FILL_CENTER (`CameraBackgroundUv` now).
  `CameraFovCalculator.computeStreamHorizontalFov` takes all three and
  `CameraPreview` reads the crop region out of the capture results. Deriving it from the lens alone
  reported 36.7° where fitting the terrain profile to the camera image measured ~32° — 14 % wide,
  which squeezes the whole overlay towards the centre and cannot be corrected by panning. The
  geometry-only path stays as the fallback for devices that report no crop region.
- **A measured FOV already contains the zoom; an unmeasured one does not.** `CameraPreview` says
  which it is handing over, and the view models divide only by the zoom the camera did *not*
  perform. Dividing a measured FOV by the full zoom ratio counts the zoom twice.
- **Zoom belongs to the camera and the overlay, or to neither.** `cameraFovHorizontal` is
  `baseFov / zoomRatio`, so a pinch that never reaches `CameraControl.setZoomRatio` shrinks the
  overlay while the image stays put. `attachCamera` is how the control gets there. Sun AR has no
  zoom at all — it only added a variable to the alignment — so its FOV *is* the measured one.
- **A drag in Sun AR is a calibration, not a pan.** It moves `calibration*` through
  `nudgeCalibrationBy` and never pauses the sensors: the overlay keeps tracking while the finger
  walks it onto the ridge, and letting go snaps nothing back. The freezing pan stays for Night Sky's
  manual mode, and for Sun AR under a virtual place (`Observer.dragPans`), where there is no ridge to
  calibrate against and a drag that did nothing left turning the phone as the only way to look round.
  That pan starts level, as Night Sky's does (`OrientationTracker.levelPanMatrix`: the phone's roll
  dropped over 350 ms of ease-out rather than in one frame, where the camera looks kept; `RollEase`,
  which Night Sky's manual take-over uses too, except within 10° of the zenith or nadir); frozen as it was, a phone held at a slant kept the ridge
  slanted for the whole pan. It stores nothing and leaves the calibration alone; the top bar's compass button ends it, and
  so do changing the place and re-entering the screen (`SunArViewModel.endPan`). The *stored* calibration is clamped to ±20° in both axes — a compass is wrong by
  degrees, and anything larger kept for the next launch would be indistinguishable from a broken
  magnetometer. The drag itself is not bounded in azimuth (next invariant but one).
- **A compass is judged by what it does, never by `values[4]`.** The rotation vector's heading accuracy
  is a coarse step per session on the Pixels (30° all along on a Pixel 7 Pro, 60° or 120° on a Pixel 10
  Pro, and 30° there too when the overlay stood 180° out), and the old "beyond ±20° is UNRELIABLE" rule
  kept the compass chip up forever on a compass that was right, figure eights or not. `event.accuracy`
  said MEDIUM/HIGH on both phones. `CompassConsistency` compares ψ (`YawOffset`, the compass minus the
  game vector) across directions: binned by the game vector's camera azimuth over 20 s, slow turns only
  (3–120 °/s, camera within 60° of the horizon, game vector settled). A spread over 8° across 90° of
  directions is INCONSISTENT (Pixel 10 Pro: ±22°, the same on every turn, a residual bias turning with
  the phone), within 4° CONSISTENT (Pixel 7 Pro: 1.8° over a full turn); a still phone adds nothing,
  because ψ also drifts slowly and a radiator moved it 3° with the phone still. A field strength
  outside ±40 % of the WMM value (20–75 µT without a position) for 2 s is INCONSISTENT at once (a
  magnet read 202 µT). `HeadingLock.compassState`: accuracy 0 is UNRELIABLE, then the evidence decides,
  and only without evidence the accuracy. `CaelisCompass` logs it in debug builds behind the Settings
  debug switch (off by default; the switch is not shown in a release, the log carries the expected field).
- **A hand alignment past ±20° is never refused; the excess holds for the session only.**
  On a Pixel 10 Pro's first start the overlay stood ~180° out: the built-in magnets put a ~450 µT
  offset on the magnetometer (ten times the Earth's field) and until the fusion has estimated it the
  rotation vector's north is anywhere. It was once allowed only while the compass was not OK and the
  gyro held the heading; that blocked real corrections, because steel nearby adds a field fixed in the
  world, which shifts north equally in every direction and passes `CompassConsistency` as CONSISTENT.
  A hand alignment (drag, nudge) puts what the ±20°
  calibration cannot hold into `OrientationTracker.coarseHeadingOffsetDeg` (`CoarseHeading`): in the world-Z term and
  in `getReferenceMatrix` (the automatic alignment searches around it), but not in ARCore's north
  (`getCompassReferenceMatrix`; `SensorPoseSource` hands it over with the calibration, applied on top
  — inside the reference `HeadingFusion` would reject the jump as an outlier for 30 samples), never stored,
  cleared by a new session and by a reset. An azimuth alignment locks the heading, so the compass does
  not turn the overlay away again; on a phone without a game rotation vector there is no lock, and a
  compass that converges later moves it (drag again). A wrong drag costs only this session. The
  automatic alignment's window stays ±20° around it, and the pitch stays clamped to ±20°.
- **One compass correction per phone.** `ar_azimuth_offset` / `ar_elevation_offset` are shared by
  both AR screens; the old `sun_ar_*` and `night_sky_*` keys are read only to migrate from and never
  written again. Aligning against a ridge by day is what makes the stars line up at night.
- **Automatic alignment refuses rather than guesses.** `SkylineMatcher` returns null unless enough
  columns carried a boundary, the photographed skyline has at least half the relief the terrain does,
  the residual minimum stands out from the average candidate, no second minimum 2° or more away fits
  nearly as well (a repeated ridge), the winner is not on the window's edge, and the fit is under 0.5°. A confident
  wrong alignment is worse than none, because from the outside it looks measured. Its vertical offset
  comes from a low quantile of the differences, never the median: trees and roofs stand above the
  bare-earth model and never below it, so a median folds the average tree height into the calibration.
  Every refusal carries its reason (`SkylineFit.refusal`), shown to the user and logged as `CaelisAlign`
  in debug builds, which also keep the frame, pose and profile under `filesDir/debug/` (`AlignDiagnostics`).
- **The extractor proposes, the terrain chooses.** `SkylineExtractor` keeps every clear downward step
  of a column as a candidate (up to six) and never decides which one is the skyline; each shift of
  `SkylineMatcher.fitCandidates` takes, column by column, the candidate nearest the terrain under that
  shift, and the gates are judged on that curve, where every shift had the same freedom — never after
  the winner had chosen, which would make the fit confirm itself. On top of the gates above, 60 % of
  the columns must have a candidate on the terrain at the winner, and the relief the photographed
  skyline is compared against is the terrain's under the *corrected* compass. Any single rule per
  column was wrong somewhere: the strongest step put the boundary on a sunlit wall below a hazy ridge,
  the first step from the top put it on the underside of a cloud above it on a backlit roof, and all
  six attempts there were refused. With one candidate per column the fit decides exactly what
  `SkylineMatcher.fit` does.
- **Sun AR aligns itself at every start, and the fit is the whole calibration.** A stored calibration
  does not survive a restart: the heading it was measured against was gyro-held from that session's
  compass reading, and on the device the next start put the ridge 11° out. `AutoAlignPolicy` attempts
  as soon as a profile, a camera frame and a still phone are there, retries a refusal after 3 s backing
  off to 10 s, stops for the session on the first accepted fit, and stops for good on any hand alignment
  (drag, nudge, or a successful press of the button) until a reset. Sensor path only. The fit is made
  against `getReferenceMatrix` (no calibration in it) over the whole ±20° azimuth range and replaces the
  calibration with `setCalibration`; a stored value, even one stuck at the clamp, cannot bias it, and an
  answer outside ±20° is refused rather than clamped. The search window was ±8° once and refused that
  11° every time.
- **The search radius is estimated before the ring is fetched, not after.** `HorizonRangeEstimator`
  works from the observer's own tile, which is mandatory anyway, so a valley floor never downloads
  eight neighbours to discover they change nothing. The bound is real: past the distance where a peak
  of the highest elevation nearby would sink below the skyline already found, nothing out there can
  change the answer.
- **A stored calibration must never freeze the sensors.** `OrientationTracker.setPanOffsets` pauses
  tracking on purpose — it is the drag gesture. Restoring a saved offset goes through
  `setCalibration`, which folds into the live matrix on every sensor sample and leaves tracking
  alone; restoring it through `setPanOffsets` opened the AR screen with the overlay frozen for
  anyone who had ever calibrated, which made the stored value worse than useless.
- **After an alignment the heading is gyro-held, not compass-held.** `OrientationTracker` still draws
  `TYPE_ROTATION_VECTOR` and also listens to `TYPE_GAME_ROTATION_VECTOR`; ψ between the two
  (`YawOffset`, same-timestamp pairs only) carries every compass excursion. An azimuth alignment
  (drag, nudge, determined auto-align) locks ψ for the session (`HeadingLock`) and from then on the
  correction cancels later changes of ψ; a restored calibration does not lock, and a reset or a new
  session unlocks it. Indoors the compass needed +14° by a window and −7° on the roof, and the
  rotation vector alone pulled an aligned overlay off again as soon as the phone turned towards
  different steel. Do not draw the game vector itself: on a Pixel 7 Pro it visibly trailed a tilt.
  The correction is taken with ψ from the pose's own instant (`PsiHistory`,
  `HeadingLock.correctionDegreesAt`), not the newest ψ: a pose drawn at a camera image's instant is
  50-90 ms old, and with the newest ψ every step of the magnetometer fusion in between showed as a
  sideways twitch of the whole skyline (`OrientationLockedPoseInstantTest`).
- **No heading is locked before the game vector has settled.** After a start the game vector's tilt
  stood 10.8° off the rotation vector's and converged over ~15 s, its yaw with it; an auto-align
  10 s in locked ψ mid-convergence and the lock then "cancelled" 5.8° of convergence in 12 s, which
  turned the overlay off the ridge it had just matched (it looked like the horizon sinking).
  `GameVectorSettle` calls it settled once the two tilts agree within 0.1° for 2 s (or after 20 s);
  the automatic alignment waits for it, and a lock requested earlier (`HeadingLock.isLocked`) only
  takes hold (`isHolding`) at the first settled sample, staying on the compass the fit was made
  against until then.
- **After a fast swing the tilt is brought back onto gravity, and only then.** On a Pixel 10 Pro a
  300-380 °/s swing left the rotation vector's camera elevation 1-2° above the accelerometer's for
  about 4 s, and the overlay sank below the ridge and crept back (the capture results showed OIS and
  EIS off, so it was not the picture). `TiltRecovery` follows the gravity error only within 4 s of a
  swing over 100 °/s, with the phone still (gyroscope, after a 0.25 s hold) and the accelerometer near
  1 g, fast while it stands 0.3° off and slowly closer in; outside that window it fades out and the
  accelerometer is not consulted at all. Following gravity at rest, even slowly, put the hand's tremor
  into the line: a quarter-second version bobbed visibly, a slow one was still visible next to the
  fusion alone. Debug builds have an A/B switch (`disableTiltRecovery`).
- **An aligned heading is checked against the skyline again, and moved only by what changed since.**
  On a Pixel 10 Pro the gyro-held heading came back 0.6-1.8° beside the ridge after 300-380 °/s
  swings, and nothing on the phone can tell whether the game vector or the compass moved (on a
  later run the compass jumped 3.1° over three swings while the skyline said 0.28°). Once a session
  is aligned and the gyro holds the heading, Sun AR fits the skyline again 1.5 s after a swing over
  100 °/s (`OrientationTracker.swingCount`) and every 20 s at rest (`HeadingRefinePolicy`), and turns
  the heading (`shiftHeadingBy`, which is not an alignment: no lock, no stop of anything) by the fit
  minus a baseline, gliding over 250 ms. The baseline is zero after an accepted fit; after a hand
  alignment it is measured once, before the next swing, as where the fit puts the ridge against where
  the hand did, so the hand's choice is kept — the hand still outranks the fit ("Sun AR aligns
  itself at every start" above). A step under 0.2° is noise and is left alone, one over 3° is refused, a frame from before
  a later swing is dropped, and a flat skyline answers nothing. One fit moves nothing: a second one
  1 s later must agree within 0.3° (their mean is taken), and two steps in opposite directions with
  no swing between them stop the check until the next alignment. On Ještěd over a sea of fog the
  skyline was the fog's flat top with two hilltops out of it, the terrain had just enough relief to
  pass the matcher, and the fit's shallow minimum wandered a degree or two between frames; every
  check glided the overlay and its labels one way and back. Sensor path only, silent; debug builds
  log it as `CaelisAlign headingCheck` (with the pending step and the suspension).
- **Sensor matrices are row-major.** `SensorManager` writes them row-major; convert a slerped
  quaternion with `QuaternionSlerp.quaternionToRowMajorMatrix`, never the column-major
  `quaternionToRotationMatrix`. Mixing the two transposed the auto-align's synchronized matrix and
  put the first heading of the gyro-held tracker ~90° out.
- **Dropping a pan is not forgetting the calibration.** `resumeSensorTracking` and `startSensors`
  clear `pan*` and keep `calibration*`; only an explicit reset clears both.
- **Refraction is never taken away below the horizon.** `AtmosphericRefraction` is the one correction for
  Sun and Moon. Saemundsson stops at −0.8333°, and returning 0 there made the apparent elevation jump 0.6°
  (a step in the day arc); fading it out afterwards (over 1°, then 5°) left a bend, because above the
  horizon the arc lies 0.1–0.6° over its geometric position and underground it has to be brought back.
  Measured by `ArcBendTest`: 1.5–2.5° of turn per two-minute step at the horizon against 0.3–0.5°
  elsewhere. Now the correction keeps growing at the formula's slope and settles on a constant, so the
  arc underground runs parallel to the geometric one, about a degree above it. Only the part of the
  arc that is underground is affected, and nothing there is compared with a real object.
- **Zero allocations on the AR render loop.** A frame of either AR screen is matrix and uniform writes
  plus uploads only when data changed; geometry is rebuilt on data changes (`SunArScene`,
  `NightSkyScene`), the mark batches (`LabelBatch`, `GlyphBatch`) upload only a listing that differs
  from the last one, the atlas is redrawn only when its text or style changes, and the Compose
  overlays draw through pre-allocated paints and buffers.
- **The AR skies render into a TextureView, never a SurfaceView.** SurfaceFlinger presents a
  SurfaceView's buffers independently of the window, and on a Pixel 7 Pro the Compose labels slid
  visibly against the stars during a pan. A TextureView is composited by the window, but **not in the
  vsync its frame was rendered in** (next invariant). The camera picture is part of the Filament frame
  (`CameraBackground`, fed by `CameraFrameSource`); there is no `PreviewView` under the sky any more,
  and putting one back would show a picture composited apart from the sky, tens of milliseconds older.
- **Everything anchored to the sky is drawn in the Filament frame; Compose draws only what is fixed to
  the screen.** Names, DSO and meteor glyphs, the selection reticle, the grid's labels and dots, Sun
  AR's time bubbles, rise/set badges and the sun and moon discs are sprites of a `SpriteAtlas`
  (`label.mat`, drawn with Android's own text stack, colours baked in) and distance-field glyphs
  (`glyph.mat`), pinned to a sky direction and sized in screen pixels. They were a Compose overlay
  drawn in the same vsync from the same pose; measured on a Pixel 7 Pro (`onSurfaceTextureUpdated`
  against `renderFrame`), the TextureView latched a GPU frame a median 19.8 ms after it was rendered,
  only every other frame at 120 Hz, so the overlay ran 2 or 3 renders ahead of the stars, changing
  frame to frame — held in the hand the names shook against the sky, still they did not. Only the
  off-screen chevron and pointers (on the screen edge, not the sky) and debug layers stay in Compose.
  `OverlaySpriteDeviceTest` checks on the GPU that a mark lands within a pixel of `SkyProjector`.
- **The overlay is drawn with the pose at the timestamp of the camera image it is composited with.**
  Each frame latches the newest image first and takes the pose at *that image's* instant
  (`CameraFrameSource.poseTimestampNs` -> `OrientationTracker.getRenderMatrix`), and keeps that
  image's instant for as long as the image stays on screen. The newest sensor sample is only for
  frames with no picture to match (Night Sky outside planetarium mode, no image yet, a stalled or
  non-realtime-clock camera — `PoseTimestampPolicy`). The newest pose over an older picture ran the
  overlay ahead of the ridge on every turn.
- **Night Sky runs the camera only in planetarium mode, and only while its picture can be seen.**
  Outside planetarium mode the sky is a dark dome with the stars (turning the Milky Way off does not
  bring the camera in), and the Milky Way panorama has no alpha and covers the whole sphere, so with it
  on the camera stays off in planetarium mode too. Otherwise the camera is unbound
  (`NightSkyCameraPolicy`) and the sky is drawn with the live pose every vsync. With
  the camera running under the default Milky Way, the previous invariant posed the sky at the images'
  instants and the stars moved 15-30 times a second on a 120 Hz Pixel 7 Pro, invisibly to the user
  and far less smoothly than a planetarium app. Without the camera the field of view is predicted from
  its characteristics (`stillBackCameraFov`, no device opened) and a FOV measured earlier stays. The
  camera permission is asked for only when the picture becomes wanted, never on entry, and a refusal
  leaves the sky drawn with a chip that offers it again, not a screen that blocks it. The
  orientation flow is never read in the Night Sky composition: it changes every 15 ms, and reading
  it there recomposed the sky 61 times a second; the HUD reads it through `WholeDegreesPolicy`.
- **The camera picture is cropped by `CameraBackgroundUv`, from the same FILL_CENTER fit as the FOV.**
  `CameraFovCalculator` assumes the stream is turned upright and scaled until it covers the
  viewport; the UVs do exactly that, so the picture and the overlay cannot disagree about what is
  on screen. Texture origin is the first row in memory (top-left), v down; `CameraBackgroundDeviceTest`
  checks that on the GPU. Night vision never tints the picture, only the sky layers.
- **Every camera image handed to Filament is closed in its release callback, from a fixed pool.**
  `CameraBackground` owns a few preallocated `Runnable`s (no lambda per frame); a lost callback
  leaks one of the reader's four images and, after enough of them, freezes the picture.
- **The camera is bound first, and Sun AR's sky is shown with its picture.** Opening the camera is
  the slowest part of entering an AR screen (~250-300 ms from open to first image on a Pixel 7 Pro),
  so `CameraPreview` binds in the effect phase (`DisposableEffect` + undispatched coroutine, the
  provider used at once when ready), before the sky's scene is built, and `MainActivity` starts CameraX
  at launch. Sun AR's sky stays hidden until a frame contains the picture (`SkyRevealPolicy`; at most
  700 ms after its first frame, at once without a wanted picture); revealed on its first frame, the grid
  stood on an empty dark sky for ~0.4 s (~0.5 s cold) on every entry. Effects that build from the sky's
  surface are keyed by the value read in composition: reading the state inside the effect built the
  scene and the picture twice per entry.
- **One matrix feeds the GPU and the CPU.** The tap hit test, the off-screen pointers and which marks
  are listed project through the scene's `SkyProjector`, updated in the same call that sets the
  Filament camera; the marks themselves are projected by the GPU from that camera.
- **ARCore is consent-gated, and `ar/pose/ArCoreSessionController.kt` is the only file that can start
  it.** ARCore is a client for Google Play Services for AR, which reports to Google on its own terms
  and cannot be inspected from here. `arcore_consent` and `geospatial_consent` default to off
  (`ArCoreSettings`; Geospatial can never be on without ARCore), and the controller reads them through
  a `suspend () -> Boolean` in front of every availability probe, install request and `Session(`
  construction, treating a failed read as "no". Not even `ArCoreApk.checkAvailability` runs without
  consent, `requestInstall` is reachable only from a click (`requestInstallFromUserAction`, callable
  from `ui/` alone), and Geospatial needs a build-time API key (`local.properties`
  `geospatial.api.key` or `CAELIS_GEOSPATIAL_API_KEY`, never committed; the switch is hidden without
  it). `NetworkIsolationTest` pins all of this, plus the exact manifest permission set.
- **ARCore and CameraX never own the camera together, and the hand-over has an order.** ARCore opens
  the camera device itself. Before anything moves, `ArCoreHost.availability` is asked *while CameraX
  still has the camera*, so a phone that cannot run ARCore never loses its picture to a failed start
  (not asked again until consent is flipped). CameraX -> ARCore: `cameraXEnabled` goes false, the preview unbinds and
  reports the device really closed (`onCameraReleased`; `unbind` alone only starts closing it), then
  the session starts. ARCore -> CameraX: the session is paused first, then CameraX is re-enabled.
  A pinch above 1x, a withdrawn consent, a failed start (30 s backoff) or a session that delivers
  nothing for 4 s each return the camera to CameraX at once; a session still *starting* is `close`d,
  not paused, because only close makes the controller's suspended start give up before opening the
  camera. The activity pausing pauses the session and resuming restarts it with no CameraX in between.
  `CameraOwnerPolicy` decides, `SkyPoseRig` executes, `SkyPoseRigTest` pins the order. With consent
  off the rig never builds the ARCore host at all.
- **ARCore may own the picture while the sensors own the pose.** `PoseArbiter` hands the pose to ARCore
  only when consented, TRACKING, the heading estimate has converged and the zoom is exactly 1x, and
  hands it back on the very frame any of those fails (a stalled session counts as lost after 250 ms).
  A dark sky pauses ARCore within moments; the sensors then draw at the ARCore image's own timestamp
  and the camera does not change. Tracking regained or a new session starts the yaw estimate over
  (`RealignTrigger`): relocalisation can leave ARCore's world rotated while looking healthy.
- **The standing calibration is applied on top of both pose sources, identically, and is never in the
  ARCore north reference.** ARCore's world is turned to ENU by one yaw (`ArYawEstimator`: Geospatial's
  orientation when consented, keyed and accurate, else the sensor path's heading incl. declination and
  heading lock, averaged by `HeadingFusion`), measured against `OrientationTracker.getCompassReferenceMatrix`,
  which excludes the calibration and the coarse heading correction. `ArCorePoseSource.renderMatrix` then applies `applyCalibration` with
  the tracker's current coarse correction plus calibration on every call, so a drag or nudge moves the overlay at once and is
  never counted twice. `getReferenceMatrix` also refuses a timestamp the history does not cover: the
  ring buffer clamps, and a clamped pose passed off as the right instant is a yaw error.
- **In ARCore mode one field of view feeds everything.** It comes from ARCore's projection matrix
  (`ArCoreFov`, the viewport's own horizontal FOV) and is published through the same `setCameraFov` as
  CameraX's measured one; the rig forwards CameraX's only while CameraX is the camera, because the
  layout listener of an unbound preview would otherwise overwrite it. The picture is fitted by ARCore's
  own display geometry (`Frame.transformCoordinates2d` -> `CameraBackgroundUv.fromCornerSamples`);
  whether ARCore's TEXTURE_NORMALIZED has v down is `ArCoreFrameSource.TEXTURE_V_IS_DOWN`, the one
  switch that mirrors the picture and that only a device can confirm. Automatic alignment in ARCore
  mode uses the frame's own Y plane (`LumaRotation`), pose and fill scale (`LumaFramePose`).
- **The terrain horizon's orientation lives in geometry, not in a texture coordinate.** The AGSL
  shader once read the profile strip with the panorama's `texU` (north in the middle of the image)
  and drew the whole skyline half a turn out — a ridge due north appeared due south, and it looked
  entirely plausible. `HorizonMeshBuilder` puts vertex i at azimuth i / 4°, so north is sample 0 by
  construction; the panorama keeps its own `+ 0.5` in `landscape.mat`. `NightSkyHorizonOrientationTest`
  renders the real `TerrainRing` through `terrain.mat` offscreen against a profile with terrain in
  one direction only and checks all four cardinal points, so a quarter-turn is caught as well.
- **Polyline quads are wound as an outline.** `LineBatch` writes A-left, A-right, B-right, B-left
  with `side` relative to the A -> B normal at both ends; with B's sides swapped the two triangles
  crossed into a bow tie and every densely sampled arc read as a saw blade. Curves pass their
  neighbours (`addJoinedSegment`) so joints are mitred instead of notched.
- **AR projections scale immediately on zoom without waiting for camera metadata.** CameraX capture
  results and crop regions lag behind `setZoomRatio` by tens of milliseconds. Decoupling the AR geometry
  scaling via `zoomFactor` computed directly from the requested zoom ensures instant 60/120 Hz response
  without overlay tearing or lag.
- **A gesture that starts in a system zone belongs to the system.** `SystemGestureZone`: 28 dp on
  either side (back) and the bottom system-gesture inset, at least 28 dp (home, recents). Such a drag
  neither pans nor calibrates and is not consumed; a tap there is still a tap. The sides were once only
  left unconsumed, and swiping Sun AR away to the home screen still moved the stored calibration twice
  (−2.4/−11.1° to −5.6/−6.7° to 3.0/−6.5°).
- **Contextual back handler in AR screens prioritizes dismissing active overlays.** Pressing back must
  dismiss open bottom sheets (layer settings, object details), search bar, or disambiguation dialogs
  before navigating out of the AR screen. A Night Sky detail reached by tapping a name in another
  one goes back to that one first (`DetailHistory`); a body chosen any other way starts the history
  over, so back never returns to something from before the user picked a new body.
