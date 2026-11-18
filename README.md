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

The dashboard shows the PC's CPU, MEM, DISK and NET, read over HTTP from a small Prometheus-text server.

1. On the PC: `node server/metrics-server.js` (port 9100).
2. Open the port: `sudo firewall-cmd --add-port=9100/tcp`.
3. Set `METRICS_URL` in `MainActivity.kt` to the PC's LAN IP, then rebuild. Tablet and PC must share the network.

The SD card card is gone: the tablet's own metrics are not shown. If the server is unreachable, all cards read unavailable until it returns.

## Limits

`LocalMetricSource` reads CPU from `/proc/stat`, blocked for apps on API 26+. The app targets an API 24 tablet; on newer devices plug in another `MetricSource`.
