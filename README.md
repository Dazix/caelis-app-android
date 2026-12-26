<div align="center">
  <img src="./design/logo/png/caelis-icon.png" width="128" height="128" alt="CAELIS logo"/>

  <h1>CAELIS</h1>

  <p><b>Time-lapse through the camera app you already use, and a sky planner that knows your horizon.</b></p>

  <p>
    <a href="https://caelis-app.com/"><img src="https://img.shields.io/badge/website-caelis--app.com-0E1433?logo=googlechrome&logoColor=white" alt="Website: caelis-app.com"/></a>
    <a href="https://play.google.com/store/apps/details?id=com.dazix.caelis"><img src="https://img.shields.io/badge/Google_Play-download-0E1433?logo=googleplay&logoColor=white" alt="Google Play: download"/></a>
    <a href="https://github.com/Dazix/caelis-app-android/actions/workflows/ci.yml"><img src="https://github.com/Dazix/caelis-app-android/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"/></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/licence-GPL--3.0-0E1433" alt="Licence: GPL-3.0"/></a>
    <img src="https://img.shields.io/badge/Android-11%2B-0E1433?logo=android&logoColor=white" alt="Android 11+"/>
  </p>

  <a href="https://play.google.com/store/apps/details?id=com.dazix.caelis"><img src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" height="80" alt="Get it on Google Play"/></a>
</div>

## What is CAELIS

CAELIS is an Android intervalometer. It presses the shutter **inside your own camera app** on an exact
schedule, so every frame of a time-lapse keeps that app's full picture quality — HDR+, Night Sight and all.

It also helps you plan the shot. Point the phone at the landscape and see where the **Sun and Moon** will
rise and set **behind the real hills**, with the peaks named. At night, the **Night Sky** view shows stars,
planets and constellations over the camera picture.

No ads, no analytics, no account. Open source under GPL-3.0.

<p align="center">
  <img src="site/assets/img/time-lapse-en-540.webp" width="200" alt="Time-lapse session over the camera app"/>
  <img src="site/assets/img/sun-path-en-540.webp" width="200" alt="Sun path over the landscape"/>
  <img src="site/assets/img/horizon-peaks-en-540.webp" width="200" alt="Real horizon with named peaks"/>
  <img src="site/assets/img/night-sky-en-540.webp" width="200" alt="Night sky with constellations"/>
</p>

## Features

**Time-lapse**
- Shoots through Google Camera or any other camera app; can also tap any point in any app at a fixed rate.
- Exact timing: a late shot never shifts the rest of the series.
- Ramping: the interval slowly changes, e.g. a sunset that slows down as the light goes.
- Stops on shot count, duration, low battery or full storage.
- Floating panel and notification with countdown, pause and stop.
- Optional check that each shot really produced a photo.

**Sun & Moon AR**
- Sun and Moon paths, hours, golden hour and twilight over the camera picture.
- Real horizon from terrain data: the time the Sun actually disappears behind the ridge.
- Peak names on the skyline (OpenStreetMap).
- Plan from anywhere with saved places, in that place's time zone.
- Red night mode that keeps your eyes dark-adapted.

**Night Sky AR**
- Stars, planets, the Moon, 88 constellations, Messier objects and meteor showers.
- Search, tap for details, rise and set times against your real horizon.
- Time travel ±12 h or to any date.

**Forecast**
- A 7-day photographer's forecast for a saved place or your current location: sunrise and sunset score from the
  cloud layers and the clear window toward the Sun, hourly cloud timeline, morning fog and sea of fog,
  night-sky score (darkness, cloud, Moon) and aurora outlook.
- Needs your consent to fetch weather data (Open-Meteo, CC BY 4.0; Kp forecast by NOAA SWPC).

**Languages:** English, Czech, Slovak, Polish, German.

## Privacy

- The app needs the **accessibility permission** to press the shutter. It uses it for nothing else.
- Two things use the network, each only after you agree to it separately. **Terrain** (elevation and peak
  names): all that is sent is the name of a 1°×1° map square — no position, no identifiers. The files come from AWS and
  GitHub, and, only if you turn on *Smaller terrain tiles* in the debug options, from the app's own server,
  which can tell from the level of detail asked for which squares are within about 10 km of you. **Forecast**:
  the position of the saved place you chose, as you entered it, or your current location rounded to about 10 km (plus points toward the Sun and around it, rounded), goes
  to Open-Meteo, and nothing about you to NOAA; no identifiers, though the servers see your IP address like any website.
- All network code lives in [two files](app/src/main/java/com/dazix/caelis/data/horizon/DemTileDownloader.kt)
  ([the other](app/src/main/java/com/dazix/caelis/data/forecast/ForecastClient.kt) is the forecast),
  and a test fails the build if a third one appears.
- The map for choosing an offline-terrain area is drawn from data inside the app; nothing is downloaded
  for it.
- You can delete the `INTERNET` permission and build without it; terrain then comes from a file you import
  and the Forecast screen is unavailable.
- **Google ARCore is optional and off by default.** When you turn it on, Google Play Services for AR
  sends data to Google on its own terms, which this app cannot see or limit.

Full details: [Network and ARCore](docs/DEVELOPMENT.md#network-and-arcore).

## Install

- **[Google Play](https://play.google.com/store/apps/details?id=com.dazix.caelis)** — the easy way.
- **From source** — needs JDK 21 and an Android SDK with platform `android-37.1`:

  ```bash
  ./gradlew :app:assembleDebug
  adb install -r app/build/outputs/apk/debug/app-debug.apk
  ```

On first start the app walks you through the permissions it needs. Then pick a camera app, tap
**Calibrate**, and tap the shutter once.

## For developers

Building, testing, releasing, the architecture and the trade-offs are in
**[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)**. The device test harness is described in
[scripts/README.md](scripts/README.md), and [AGENTS.md](AGENTS.md) holds the rules for working on the code.

## Licence

Copyright © 2026 David Šanda. Released under the **GNU General Public License v3.0** or later, without any
warranty. See [`LICENSE`](LICENSE).
