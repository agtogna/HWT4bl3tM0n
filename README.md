# HWT4bl3tM0n

Tablet dashboard: an Android app (Kotlin, Jetpack Compose) showing live metrics of a PC, read via unprotected HTTP (see  [agtogna/fancontrolPromServer](https://github.com/agtogna/fancontrolPromServer) which exports this data as a plugin for [FanControl](https://getfancontrol.com/)). Tap the screen to cycle through the views: stacked (filled) chart, ECG chart, Grafana-style time series, slices, the raw data and mapping, and (when the server has `/metrics_full`) a scrolling page of every line it serves.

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
- CI: `.github/workflows/ci.yml` runs the debug and release builds, the unit tests and the server tests on every push to `master` and on pull requests; the debug APK and the test reports are kept as run artifacts.
- Release: pushing a tag `v*` (`git tag v1.0 && git push origin v1.0`) builds the APK signed with the keystore in the repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`, and attaches it to a GitHub Release. Without those variables (local builds) `assembleRelease` keeps using the debug key.

## PC metrics

The dashboard shows the PC's CPU, MEM, DISK, NET, TEMP and FAN. The tablet's own metrics are not shown. The app does not read any sensor itself: it polls an HTTP server on the PC with plain `GET` requests, once a second, at `http://<pc>:9117/metrics_compact` (the series keys come once from `/metrics_layout`; `/metrics` is the fallback and `/metrics_full` feeds the last page). The bodies are [Prometheus](https://prometheus.io) text, and 9117 is the only port the app scans.

### Where the readings come from

- **FanControl plugin (the intended source).** [agtogna/fancontrolPromServer](https://github.com/agtogna/fancontrolPromServer) is a plugin for [FanControl](https://github.com/Rem0o/FanControl.Releases) (Rem0o, Windows) that serves FanControl's own sensors: the temperatures behind each fan curve, custom and mix sensors, fan RPM, and the LibreHardwareMonitor CPU, memory, storage and network readings. It is unofficial: it finds FanControl's engine by reflection, so a FanControl update can break it (tested on FanControl 0.286 and 0.288, Windows 11). Its README covers building it, installing the DLL into FanControl's `Plugins` folder and checking it with `curl http://127.0.0.1:9117/metrics`.
- **`server/metrics-server.js` (a stand-in).** A zero-dependency Node server in this repo that follows the same schema from the PC's `/proc` and hwmon data, so it runs on Linux only. Use it to try the app without FanControl, or on a PC that has none. It implements only part of the schema (see `AGENTS.md`). No fan sensors? `FAKE_FANS=1 node server/metrics-server.js` fakes two fans for testing.
- **The schema.** `METRICS_SCHEMA.md` is a copy of the plugin repo's file of the same name: endpoints (`/metrics`, `/metrics_full`, `/metrics_layout`, `/metrics_compact`), metric names, labels and units. The plugin repo is the source of truth; edit it there and copy it back.

### Set up

1. On the PC, run one of the two sources above, so that `http://<pc>:9117/metrics` answers (9117 is the only port the app scans).
2. Let port 9117/tcp reach the PC. The plugin listens on all interfaces, which on Windows needs a one-time URL reservation (`netsh http add urlacl`) and a firewall rule; the plugin's README has the exact commands. For the Node server: Fedora's default zone already allows ports 1025 and up.
3. Put tablet and PC on the same network.

How the app finds and polls the server:

- **Find.** It asks the last host that answered first (1 s), then scans its own /24 for `:9117` `/metrics` (64 probes at a time, a few seconds). To pin an address instead, pass a URL to `FanControlMetricSource(url)` in `MainActivity.kt`.
- **Poll.** It reads `/metrics_layout` once and then `/metrics_compact` every second (plain `/metrics` if the server lacks them). The last page of the tap cycle shows `/metrics_full` when the server has it.
- **Server stops.** The cards read `n/a`, polling backs off from 1 s to 30 s on the same address, and they recover on their own.
- **No server found.** After 1 minute the scan gives up and the cards read `off`; relaunch the app to scan again.
- **Screen off and on.** The address found is kept and polled again without a scan, unless it fails 3 polls (about 7 s) before answering (e.g. a new DHCP lease), which starts a new scan.

## Credits

- Font: [BoldPixels](https://yukipixels.itch.io/boldpixels) by Yūki ([@YukiPixels](https://yukipixels.itch.io/)), [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), used unmodified (`app/src/main/res/font/boldpixels.ttf`).
- Card icons: [pixelarticons](https://github.com/halfmage/pixelarticons) by Gerrit Halfmann, MIT license (see `NOTICE`).
- Libraries and the full license texts: `THIRD_PARTY_LICENSES.md`.
