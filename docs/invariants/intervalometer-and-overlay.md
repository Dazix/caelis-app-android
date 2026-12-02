# Intervalometer, Overlay, Stability & Permissions Invariants

Invariants that were bugs once in `service/`, `overlay/`, `domain/stability/`, `monitor/`, `notify/`, `verify/`, and platform permission handling. Do not undo them.

- **Timing is absolute.** Shot times come from `IntervalSchedule.targetElapsedFor`, never "now +
  interval". A late shot must not push the series. The one exception is the user's own switch
  **Interval after the photo is finished** (`AdvancedSettings.intervalAfterCapture`, time-lapse only):
  the next shot is one interval after the capture *ended*, done by moving the anchor
  (`SessionTiming.anchorShiftAfterCapture`), never by "now + interval".
- **Never tap a busy camera.** On a Pixel 7 Pro, Astro runs up to 4 min and the shutter reads "Zrušit
  fotku" (cancel photo), disabled, for the whole exposure; a 10 s series cancelled every photo. With
  `intervalAfterCapture` a capture ends when its photo appears in MediaStore (the row is pending, so
  invisible, until written: ~4 s after the UI came back), or without photo access when the camera is
  idle again; busy is a profile busy pattern **or any shutter node shown disabled**
  (`ShutterDispatcher.isCameraBusy`), which is what makes it work for camera apps without a profile.
  Capped at 10 min (`SessionTiming.captureWaitStep`), then the series goes on with a warning.
- **A mode chip is found where the modes are.** The Pixel's minibar Night Sight icon is labelled
  "Noční vidění" exactly like the carousel chip and comes first in the tree; clicking it opened the
  photo settings sheet. `CameraProfile.modeChipViewIdPatterns` (`mode_chip_text`) restricts the
  switch to the carousel, and the Czech photo chip is "Fotka". The mode is switched as soon as the
  camera app is in front after Start, retried while its chip is not drawn yet, and the first shot
  waits `MODE_SETTLE_MS` (5 s) after a switch: Astro engages only some time after Night Sight.
- **A recorded mode is replayed by element first, by position only on the same screen, and never
  past a step it cannot find.** `launchCameraMode = "custom:<id>"` replays a `CustomCameraMode`
  (`domain/cameramode/`) the user recorded over the camera app (`ModeRecordingService`, which passes
  every gesture on through `ShutterDispatcher.passThrough` and refuses the shutter).
  `StepMatchPolicy`: view id + label, then a unique view id, then a unique label on an element with
  no other view id (the minibar icon again); a recorded element that is not found is waited for and
  then stops the replay with a warning, never replaced by its position. Swipes and taps without an
  element replay by position, only when the natural screen size equals the recording's. The proof
  (`ModeProofPolicy`, the one element that became selected) skips the replay when the mode is on
  already. The recording surface goes untouchable *before* it reads the camera's screen or passes a
  gesture on, and waits 100 ms for that to take effect: while it takes touches it covers the camera,
  whose window the accessibility service then does not get (no element, no proof), and a gesture
  dispatched at once landed on the surface itself. What it stores (positions, view ids, labels) is named in the accessibility disclosure,
  the service description and the privacy policy; keep all three true when it changes.
- **A tap is not a shot.** With verification armed, `shotsTaken` moves only when verification resolves
  (`PendingShot` / `VerifyStep.resolvesShot`). A retry never increments it; a shot whose every gesture
  the platform refused is not counted at all; a shot is never counted twice on stop/pause.
- **"Unknown" always means "do not tap."** Screen state, keyguard and the foreground package are checked
  before every gesture with strict equality; an unreadable answer is a pause, not a tap.
- **The calibrated point outranks the region guess.** The bottom-centre "largest clickable node"
  heuristic is consulted last and discarded unless its bounds contain the calibrated point.
- **Calibrations are rotation-independent.** They are stored per package *and* rotation, but read with
  `SettingsStore.anyTarget` — any stored slot is usable, and a read-back miss must never erase one.
  A failed *read* is not "nothing stored": one-shot reads propagate the failure on purpose.
- **PeriodicTap is not a camera.** It runs `CameraProfiles.passthrough`; no camera profile's floor,
  latency or mode aliases may apply to it. Anything gating on a profile must use
  `CameraProfiles.forTrigger(mode)`, not `forPackage(package)`.
- **The panel must never eat a shutter tap, and must never become unreachable.** `PanelPlacement` keeps
  it off every pixel a tap can target (raw display pixels; the window uses `FLAG_LAYOUT_NO_LIMITS` and a
  separate `safe` box for the system bars), and the cloak window is scaled to the interval — at a fast
  periodic tap it is switched off entirely rather than holding `FLAG_NOT_TOUCHABLE` forever.
- **The panel stands down over our own screens** (`OverlayPolicy.suppressForOwnUi`), fed by both the
  accessibility events and our own activity lifecycle. The remembered flag survives hide/show.
- **Stop conditions are evaluated on a guard tick**, not only after a completed shot, so a session that
  is waiting or paused still stops on battery, storage or duration.
- **`FLAG_KEEP_SCREEN_ON` belongs to a session that is actually shooting**, never to a paused or waiting
  one.
- **"Phone in hand" only ever warns, and only for a time-lapse.** `HandheldDetector` decides from the
  *fraction* of gyroscope samples above 0.3 °/s over 3 s (hand ≥ 60 %, tripod ≤ 30 %, hysteresis between),
  never from the RMS or the peak: the shutter tap on a tripod is one short spike, and a peak detector
  would warn on every shot. An incomplete window, a gap over 500 ms or no gyroscope is `UNKNOWN`, which
  shows nothing and never asks. The engine writes `SessionSnapshot.handheld`, a field of its own and not
  `warning` (that slot is overwritten per shot and cleared by a resume); `OverlayPolicy.warningText`
  lets the session's own warning outrank it. It watches while counting down and shooting, not while
  paused; the home screen watches before Start and asks "start anyway?" on a positive answer only. It
  never pauses or delays a shot: a hyperlapse from the hand is a real use, and the switch in Advanced
  (`handheldWarning`, default on) is for it. The thresholds come from synthetic traces; `CaelisMotion`
  in debug builds logs the fraction and median rate they are tuned against on the device.
- **No `startForeground` on the accessibility service.** It has no foreground service type and the
  manifest declares no `FOREGROUND_SERVICE`; the notification goes through `NotificationManager`.
- **`SCHEDULE_EXACT_ALARM`, never `USE_EXACT_ALARM`.** Google Play reserves `USE_EXACT_ALARM` for alarm
  clocks and calendars and refused a release that declared it. The user grants the other one on the
  Permissions screen; without it `SessionEngine.scheduleAlarm` falls back to an inexact alarm and warns.
  `NetworkIsolationTest` pins the permission set.
- **The accessibility settings open only after the prominent disclosure's "Agree".** Play requires it for
  an app that is not an accessibility tool. Every button that opens them goes through
  `rememberAccessibilityDisclosure`, which asks each time; `AccessibilityDisclosureTest` pins that
  pressing, dismissing and declining open nothing. Keep its text true to what the service reads and does.
- **The notification permission prompt on first launch is one-shot.** On Android 13+ (API 33+),
  `POST_NOTIFICATIONS` is prompted once on first launch and remembered in DataStore
  (`notification_permission_prompted`). The app never nags the user again on subsequent opens
  regardless of whether they accepted or declined.
- **Below Android 13 the newer permission names do not exist, and checking one answers "denied"
  forever.** `minSdk` is 30. Photos are `Permissions.photos()` (`READ_EXTERNAL_STORAGE`, capped at
  `maxSdkVersion="32"`, below 13), notifications below 13 are `areNotificationsEnabled()` and their
  button opens the app's notification settings, exact alarms need no grant on Android 11 (the row is
  hidden there), partial photo access exists from 14, the fused location provider from 12 and dynamic
  colour from 12 (Android 11 gets `FallbackColorSchemes`). Lint has `InlinedApi` as an error so a
  newer constant cannot slip in, `PermissionsPlatformLevelTest` pins both sides of each level, and the
  CI job `api30-launch` opens the app on an API 30 emulator (`scripts/ci_launch_smoke.sh`). That job
  has its own workflow (`api30-launch.yml`) and runs only when a pull request touches the manifests,
  the build and dependencies, the theme or the top-level `ui/` files the launch opens; a change
  elsewhere that could break Android 11 at runtime is checked with "Run workflow" by hand.
