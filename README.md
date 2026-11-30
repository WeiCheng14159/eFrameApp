# E-Ink NFC

[![Build](https://github.com/WeiCheng14159/waveshare_eink_nfc/actions/workflows/build.yml/badge.svg)](https://github.com/WeiCheng14159/waveshare_eink_nfc/actions/workflows/build.yml)

An Android app that puts your calendar, a photo, or a note on a **Waveshare 7.5" passive NFC e-paper display**.
The display has no battery. Hold your phone against it and the app powers and rewrites it over NFC.

> **Status:** the NFC write sends the same bytes as the reference implementations and is unit-tested against a simulated panel. It has not yet been tried on real hardware.

![3-day calendar](docs/calendar_3day.png)

## Features

- **Calendar (main feature).** Your Google, Outlook or Samsung schedule in four layouts: **Today**, **3 days**, **5 days** or **Week**.
  - It reads the calendars already synced to the phone, so there is no sign-in and nothing leaves the device.
  - You choose which calendars to show.
  - With *Refresh on every tap* on, each tap writes your latest schedule.
- **Photo.** Any picture from the Gallery or Files, dithered to black and white.
- **Bing image of the day** and **NASA Astronomy Picture of the Day**, with an optional caption.
- **Google Keep note.** In Keep, open a note and tap ⋮ › Send › Send via other apps › **E-Ink NFC**. You can also type a note in the app.
- **Display settings.**
  - Landscape or portrait mounting, with a 180° flip for upside-down mounts.
  - Inverted colours.
  - Panel model: 7.5", 7.5" HD or 4.2".

| Today | 5 days | Week |
|---|---|---|
| ![](docs/calendar_today.png) | ![](docs/calendar_5day.png) | ![](docs/calendar_week.png) |

## Using it

1. Open the app and choose a source (Calendar, Photo, Bing, NASA or Note). The preview shows exactly what will be written.
2. Hold the phone flat against the back of the display, over the NFC antenna.
3. Keep it still until the phone buzzes. A progress bar shows the write.

**Outlook calendars:** in the Outlook app, go to Settings › your account › turn on **Sync calendars**. Outlook events then appear in Android's calendar list.
**NASA "rate limited":** the shared `DEMO_KEY` allows only a few requests per hour. Get a free key at [api.nasa.gov](https://api.nasa.gov) and paste it in Settings.

## Install

Download the APK from [Releases](https://github.com/WeiCheng14159/waveshare_eink_nfc/releases/latest) and install it in one of two ways:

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

[`.github/workflows/build.yml`](.github/workflows/build.yml) runs the unit tests and builds a signed release APK on every push and pull request. The APK is available as a workflow artifact.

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
├── MainViewModel.kt       state, rendering pipeline, flashing
├── Settings.kt            preferences
├── epd/                   Waveshare NFC protocol, frame encoding, panel table
├── image/                 decode / fit / rotate / dither
├── render/                calendar, note and photo page layouts
├── source/                calendar provider, Bing & NASA feeds
└── ui/                    Jetpack Compose screens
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
