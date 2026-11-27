# Tablet dashboard

Android app (Kotlin, Jetpack Compose) showing live device metrics. Tap the screen to cycle between the stacked (filled) chart, the ECG chart and a Grafana-style time series.

## Build requirements

- **JDK 17.** Gradle 8.10.2 (wrapper) fails with newer JDKs (25 and 27 give a bare version string as the error). Point `JAVA_HOME` at a 17 install.
- **Android SDK** with platform `android-35` (`compileSdk = 35`; `minSdk = 24`, `targetSdk = 34`). Set `sdk.dir` in `local.properties` (not committed) or `ANDROID_HOME`.
- Gradle needs no install: use `./gradlew`.

## Build and test

```bash
JAVA_HOME=/path/to/jdk17 ./gradlew :app:assembleDebug :app:testDebugUnitTest
```

Debug APK: `app/build/outputs/apk/debug/`.

## PC metrics

The dashboard shows the PC's CPU, MEM, DISK, NET, TEMP and FAN (hwmon sensors; `FAKE_FANS=1` fakes two fans for testing), read over HTTP from a small Prometheus-text server.

1. On the PC: `node server/metrics-server.js` (port 9117, the only port the app scans). A FanControl plugin serving the schema in `METRICS_SCHEMA.md` on 9117 works as well.
2. Open the port: `sudo firewall-cmd --add-port=9117/tcp`.
3. Tablet and PC must share the network. The app finds the PC by scanning its own /24 for `:9117` `/metrics` (64 probes at a time, a few seconds) once, then polls `/metrics_layout` + `/metrics_compact` (plain `/metrics` if the server lacks them) and, on the last page of the tap cycle, shows `/metrics_full` when the server has it (retried until found; after 1 minute with no server it gives up and the cards show `off`). The address found is kept while the app runs, so turning the screen off and on does not scan again, unless that address fails 3 polls in a row (about 7 s) after the screen comes back, e.g. after a new DHCP lease. If the server stops answering it keeps polling the same address, backing off from 1 s up to 30 s. To pin an address instead, pass a URL to `FanControlMetricSource(url)` in `MainActivity.kt`.

The SD card card is gone: the tablet's own metrics are not shown. While a server that was found is unreachable the cards read `n/a` until it returns; if none is found within a minute of start they read `off` and the app stops looking until it is relaunched.

## Credits

Card icons: [pixelarticons](https://github.com/halfmage/pixelarticons) by Gerrit Halfmann, MIT license (see `NOTICE`).
