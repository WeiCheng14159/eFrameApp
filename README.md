# eFrame

[![Build](https://github.com/WeiCheng14159/eFrameApp/actions/workflows/build.yml/badge.svg)](https://github.com/WeiCheng14159/eFrameApp/actions/workflows/build.yml)

An Android app that puts photo collections, your calendar, the picture of the day or a note on Waveshare e-paper, in two ways:

- **Wi-Fi frame.** A Raspberry Pi Zero drives a 7.5" SPI e-paper panel. The phone does all the work: fetching, layout, black-and-white conversion. The Pi runs a small, dependency-free server ([`server/`](server/)) that stores the finished 1-bit frames and cycles them on a timer. Waveshare's panel driver is bundled, so the repository has everything the Pi needs.
- **NFC tag.** A battery-free Waveshare NFC e-paper panel. Hold the phone against it and the app powers and rewrites it.

```
 Android phone (eFrame)                         Raspberry Pi Zero (eframe-server)
 ┌───────────────────────────────┐   HTTPS      ┌───────────────────────────────┐
 │ collections · calendar · Bing │  Tailscale   │ stores 1-bit frames           │
 │ NASA · photo · note           │ ───────────► │ playlist + timer              │──► 7.5" e-paper (SPI)
 │ trim / scale / cut / dither   │  48 KB/frame │ no Pillow, no Flask, stdlib   │
 └───────────────────────────────┘              └───────────────────────────────┘
          │ NFC
          ▼
 Waveshare NFC e-paper
```

> **Status:** the Wi-Fi frame runs on a Pi Zero with a 7.5" panel. The NFC write sends the same bytes as the reference implementations. Its automatic retry after a dropped link is unit-tested against a simulated panel but not yet confirmed on a physical one.

![3-day calendar](docs/calendar_3day.png)

## Features

- **Photo collections (default).** Import a folder (for example the zen drawings) or pick photos. The frame rotates through them every 3 seconds to 24 hours, in order or shuffled.
  - *Ink* style, for drawings and scans, trims the paper border, scales to fit and cuts at a black-and-white level chosen per picture. On the zen scans it matches the earlier Python frame software on more than 99% of pixels.
  - *Photo* style dithers.
  - Pictures are copied into the app and are not part of this repository.
- **Calendar.** Your Google, Outlook or Samsung schedule in four layouts: **Today**, **3 days**, **5 days** or **Week**.
  - It reads the calendars already synced to the phone, so there is no sign-in and nothing leaves the device.
  - You choose which calendars to show.
  - On the Wi-Fi frame, a background job redraws it every hour. Over NFC, *Refresh on every NFC tap* writes your latest schedule.
- **Photo.** Any picture from the Gallery or Files, dithered to black and white.
- **Bing image of the day** and **NASA Astronomy Picture of the Day**, with an optional caption. The hourly job fetches the new picture for the frame.
- **Google Keep note.** In Keep, open a note and tap ⋮ › Send › Send via other apps › **eFrame**. You can also type a note in the app.
- **Display settings.**
  - Landscape or portrait mounting, with a 180° flip for upside-down mounts.
  - Inverted colours.
  - Panel model: 7.5", 7.5" HD or 4.2".

| Today | 5 days | Week |
|---|---|---|
| ![](docs/calendar_today.png) | ![](docs/calendar_5day.png) | ![](docs/calendar_week.png) |

## Setting up the Wi-Fi frame

1. **Pi.** Deploy the server from this repo: `./server/deploy/deploy.sh <pi-host>`, where `<pi-host>` is your Pi's ssh alias, Tailscale name or IP.
   - It publishes the server on your tailnet with `tailscale serve` and prints the address, such as `https://<machine>.<tailnet>.ts.net/`.
   - It tells you how to read the access token.
   - See [server/README.md](server/README.md) for details.
2. **Phone.** Install and connect the Tailscale app, so the `…ts.net` name resolves.
3. **App.** Open Settings › *Wi-Fi frame*, enter the frame's address and the token, then tap *Test connection*. The app has no built-in address, so it works with any Pi. The panel size is read from the Pi.
4. **Zen pictures.** Copy the folder to the phone, then tap *Collection › Import folder* and pick it:

   ```bash
   adb push ~/git/e-Paper/python/zen_img /sdcard/Pictures/zen_img
   ```
5. Set *Change picture every*: a number plus **sec**, **min** or **hour**, from 3 seconds to 24 hours. Then tap **Send rotation to frame**.
   - The interval counts from the end of each refresh. The 7.5" panel takes a few seconds to redraw, so each picture stays up for the full interval.
   - Waveshare recommends at least 3 minutes between refreshes for everyday use. Very short intervals are fine for a demo but wear the panel faster.
   - The first send uploads every picture, about 48 KB each before gzip.
   - Later sends upload only pictures the Pi doesn't already have.

After that the Pi rotates on its own, with the phone off. Any other source (calendar, Bing, NASA, photo, note) is sent as a single page. With *Keep the frame up to date* on, the calendar and picture-of-the-day pages are refreshed hourly in the background.

The frame's API is documented in [docs/frame-api.md](docs/frame-api.md).

## Using it over NFC

1. Switch the output to **NFC tag** and choose a source. The preview shows exactly what will be written.
2. Hold the phone flat against the back of the display, over the NFC antenna.
3. Keep it still until the phone buzzes. A progress bar shows the write. With a collection, each tap writes the next picture.
4. If the phone slips off mid-write, the app asks you to put it back and starts the write again by itself. It never rewrites once the panel has started refreshing.

**Outlook calendars:** in the Outlook app, go to Settings › your account › turn on **Sync calendars**. Outlook events then appear in Android's calendar list.

**NASA "rate limited":** the shared `DEMO_KEY` allows only a few requests per hour. Get a free key at [api.nasa.gov](https://api.nasa.gov) and paste it in Settings.

## Install

Download the APK from [Releases](https://github.com/WeiCheng14159/eFrameApp/releases/latest) and install it in one of two ways:

- Open it on the phone.
- Or run this from a computer:

  ```bash
  adb install -r waveshare-eink-nfc-*.apk
  ```

For `adb`, connect the phone over USB with **USB debugging** on, then accept the prompt on the phone. To turn on USB debugging: Settings › About phone › Software information › tap *Build number* 7 times, then Developer options › USB debugging.

## Build

Requirements: JDK 17+ and the Android SDK (platform `android-37.1`).

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew testDebugUnitTest   # unit tests; also renders every calendar layout to app/build/previews/
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

### Release signing

Release APKs are signed with a private release key. The build reads it from Gradle properties, normally in `~/.gradle/gradle.properties`:

```properties
einkReleaseStoreFile=/path/to/release.jks
einkReleaseStorePassword=...
einkReleaseKeyAlias=...
einkReleaseKeyPassword=...
```

Without these, `assembleRelease` produces an unsigned APK that Android will not install.

### CI/CD

- [`.github/workflows/build.yml`](.github/workflows/build.yml) runs the Android unit tests and builds a signed release APK on every push and pull request. The APK is available as a workflow artifact.
- [`.github/workflows/server.yml`](.github/workflows/server.yml) lints and tests the Pi server (ruff, black, pytest with at least 80% coverage).
- Work happens on feature branches and is merged to `main` through pull requests.

Pushing a version tag publishes a GitHub Release with the APK attached:

```bash
git tag v1.1 && git push origin v1.1
```

CI reads the signing key from four repository secrets:

| Secret | Value |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | the keystore file, base64-encoded |
| `RELEASE_KEYSTORE_PASSWORD` | keystore password |
| `RELEASE_KEY_ALIAS` | key alias |
| `RELEASE_KEY_PASSWORD` | key password |

## Project layout

```
app/src/main/java/io/github/weicheng14159/einknfc/
├── MainActivity.kt        NFC reader mode, share-intent handling
├── MainViewModel.kt       state, preview, NFC writes, frame sends
├── EFrame.kt              app-wide objects shared with the background job
├── Settings.kt            preferences (the frame token is kept out of backups)
├── collection/            photo collections, folder import
├── frame/                 frame server client, sync, publisher, hourly refresh
├── epd/                   Waveshare NFC protocol, frame encoding, panel table
├── image/                 decode / fit / rotate / dither, zen "ink" pipeline
├── render/                calendar, note and photo layouts, PageBuilder
├── source/                calendar provider, Bing & NASA feeds, image cache
└── ui/                    Jetpack Compose screens
server/                    Raspberry Pi frame server (Python, stdlib only)
docs/frame-api.md          phone ↔ Pi HTTP contract
```

## How the NFC protocol works

The panel speaks a vendor command set over ISO 14443-3A (`NfcA.transceive`). Every command starts with `0xCD`:

| Step | Bytes | Meaning |
|---|---|---|
| init | `CD 0D` | wake the controller |
| select panel | `CD 00 <type>` | 7.5" = 14, 7.5" HD = 17, 4.2" = 10 |
| setup | `CD 01`, `CD 02`, `CD 03`, `CD 05`, `CD 06`, `CD 07 00` | mode, config, power on, load |
| image | `CD 08 <n> <n bytes>` × chunks | 7.5": 400 × 120 bytes, 1 bit per pixel, MSB first, `1` = white |
| refresh | `CD 18`, `CD 09` | end of data, start refresh |
| wait | `CD 0A` until `FF 00`, then `CD 04` | busy poll, power off |

Each command replies `00 00` on success.

## Credits

The protocol is ported from these projects. This app does not use Waveshare's closed-source SDK.

- [fossasia/magic-epaper-app](https://github.com/fossasia/magic-epaper-app) (Apache-2.0): Waveshare NFC protocol, ported from Dart.
- [RebornedBrain/nfc_eink](https://github.com/RebornedBrain/nfc_eink): Flipper Zero implementation, used to cross-check command meanings and timing.
- [joshuatz/nfc-epaper-writer](https://github.com/joshuatz/nfc-epaper-writer): original Android writer for these panels.

Licensed under the Apache License 2.0.
