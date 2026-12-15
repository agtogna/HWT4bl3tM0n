# HWT4bl3tM0n

Tablet dashboard: an Android app (Kotlin, Jetpack Compose) showing live metrics of a PC. Tap the screen to cycle through the views: stacked (filled) chart, ECG chart, Grafana-style time series, slices, the raw data and mapping, and (when the server has `/metrics_full`) a scrolling page of every line it serves.

## Screenshots

Tap the screen to go to the next view (SM-T819 in portrait, live data from a PC).

| Filled | ECG | Grafana |
|---|---|---|
| <img src="docs/screenshots/filled.png" width="260"> | <img src="docs/screenshots/ecg.png" width="260"> | <img src="docs/screenshots/grafana.png" width="260"> |

| Slices | Data | Full |
|---|---|---|
| <img src="docs/screenshots/slices.png" width="260"> | <img src="docs/screenshots/data.png" width="260"> | <img src="docs/screenshots/full.png" width="260"> |

## Build requirements

- **JDK 17.** Gradle 8.10.2 (wrapper) fails with newer JDKs (25 and 27 give a bare version string as the error). Point `JAVA_HOME` at a 17 install.
- **Android SDK** with platform `android-35` (`compileSdk = 35`; `minSdk = 24`, `targetSdk = 34`) and build-tools 34.0.0. Set `sdk.dir` in `local.properties` (not committed) or `ANDROID_HOME`. On Windows `local.properties` uses forward slashes and an escaped colon: `sdk.dir=C\:/Users/<you>/AppData/Local/Android/Sdk`.
- Gradle needs no install: use `./gradlew` (`gradlew.bat` on Windows).

### Why these versions

- **`minSdk = 24` (Android 7.0).** The target is an old Samsung tablet (SM-T819, API 24) that gets no newer Android. The app has to run there, so its APIs and libraries are limited to what API 24 supports, and the drawing code is written for Android 7's renderer (see "Conventions" in `AGENTS.md`: no `drawPath`, no per-frame animation).
- **`targetSdk = 34`, `compileSdk = 35`.** Raising `targetSdk` turns on newer-Android behavior changes that the tablet never gets and nothing here needs; it is not a reason to move it.
- **JDK 17, Gradle 8.10.2, AGP 8.7.3, Kotlin 2.0.21, Compose BOM 2024.10.01.** One toolchain set that is known to build and run on the tablet (`gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties`). They are pinned on purpose: Gradle, AGP, Kotlin and Compose each only accept a range of the others, and the wrapper rejects newer JDKs, so bump them together and re-test on the tablet rather than one by one.

## Build and test

```bash
JAVA_HOME=/path/to/jdk17 ./gradlew :app:assembleDebug :app:testDebugUnitTest
```

PowerShell: `$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-17...'; .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest`.

- Debug APK: `app/build/outputs/apk/debug/` (`app-debug.apk`, plus a copy named `hwt4bl3tm0n-<version>.apk`).
- `:app:assembleRelease` builds a minified (R8) APK signed with the debug key, for local installs only.
- Server tests: `node --test server/`.

## PC metrics

The dashboard shows the PC's CPU, MEM, DISK, NET, TEMP and FAN, read over HTTP from a small Prometheus-text server. The tablet's own metrics are not shown.

1. On the PC: `node server/metrics-server.js` (port 9117, the only port the app scans). The FanControl plugin serving the schema in `METRICS_SCHEMA.md` on 9117 works as well. No fan sensors? `FAKE_FANS=1` fakes two fans for testing.
2. Let port 9117/tcp through the PC's firewall if it blocks it (Fedora's default zone already allows ports 1025 and up; on Windows allow Node in Windows Defender Firewall).
3. Put tablet and PC on the same network.

How the app finds and polls the server:

- **Find.** It asks the last host that answered first (1 s), then scans its own /24 for `:9117` `/metrics` (64 probes at a time, a few seconds). To pin an address instead, pass a URL to `FanControlMetricSource(url)` in `MainActivity.kt`.
- **Poll.** It reads `/metrics_layout` once and then `/metrics_compact` every second (plain `/metrics` if the server lacks them). The last page of the tap cycle shows `/metrics_full` when the server has it.
- **Server stops.** The cards read `n/a`, polling backs off from 1 s to 30 s on the same address, and they recover on their own.
- **No server found.** After 1 minute the scan gives up and the cards read `off`; relaunch the app to scan again.
- **Screen off and on.** The address found is kept and polled again without a scan, unless it fails 3 polls (about 7 s) before answering (e.g. a new DHCP lease), which starts a new scan.

## Credits

Card icons: [pixelarticons](https://github.com/halfmage/pixelarticons) by Gerrit Halfmann, MIT license (see `NOTICE`). Font and other third-party material: `THIRD_PARTY_LICENSES.md`.
