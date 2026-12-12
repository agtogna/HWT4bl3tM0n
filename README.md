# HWT4bl3tM0n

Tablet dashboard: an Android app (Kotlin, Jetpack Compose) showing live metrics of a PC. Tap the screen to cycle through the views: stacked (filled) chart, ECG chart, Grafana-style time series, slices, the raw data and mapping, and (when the server has `/metrics_full`) a scrolling page of every line it serves.

## Build requirements

- **JDK 17.** Gradle 8.10.2 (wrapper) fails with newer JDKs (25 and 27 give a bare version string as the error). Point `JAVA_HOME` at a 17 install.
- **Android SDK** with platform `android-35` (`compileSdk = 35`; `minSdk = 24`, `targetSdk = 34`) and build-tools 34.0.0. Set `sdk.dir` in `local.properties` (not committed) or `ANDROID_HOME`. On Windows `local.properties` uses forward slashes and an escaped colon: `sdk.dir=C\:/Users/<you>/AppData/Local/Android/Sdk`.
- Gradle needs no install: use `./gradlew` (`gradlew.bat` on Windows).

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
