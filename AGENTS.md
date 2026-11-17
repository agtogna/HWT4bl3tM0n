# AGENTS.md

Android tablet dashboard (Kotlin, Jetpack Compose). Package `tech.gdservices.hwt4bl3tm0n`, sources in `app/src/main/java/tech/gdservices/hwt4bl3tm0n/`.

## Build and test

Needs JDK 17 (Gradle 8.10.2 rejects newer JDKs) and Android SDK platform 35. See [README.md](README.md).

```bash
JAVA_HOME=/path/to/jdk17 ./gradlew :app:assembleDebug :app:testDebugUnitTest
```

## Layout

- `MainActivity.kt`: `Dashboard` grid of `MetricCard`s. Tapping the screen cycles `mode` (filled, ECG, Grafana).
- `DashboardViewModel.kt`: turns `MetricSource` output into `Card`s holding a ring buffer (`SLOTS` samples, `INTERVAL_S` apart; `head` is the next slot to write, `t` the uptime ms of the newest sample, `seq` the count of samples written so far; `Card.sweep()` = `seq / SLOTS` changes exactly when the head wraps).
- `MetricSource.kt`, `LocalMetricSource.kt`, `Cpu.kt`: metric collection. Tests in `app/src/test`.
- `GrafanaChart.kt`: third mode, scrolling time series with axes (tap cycles filled, ECG, Grafana).
- `Chart.kt`: filled and ECG chart composable; `filled` adds stacked areas, a dashed grid and a lighter outline tint (so the line shows against its own fill), otherwise ECG look. Glow and head dots are shared.

## Conventions

- Charts must stay cheap per frame: cache static and completed content in `graphicsLayer { compositingStrategy = Offscreen }` layers; per frame redraw only the head segment and move the clip. No per-frame allocations.
- A cached layer's draw lambda must not capture the newest `card` unless it should re-record every sample: the completed-samples layer does (once per sample), the old-sweep layer uses a card snapshot from `remember(card.sweep())` (once per sweep). Per-frame draws (head canvas, old-sweep clip) sit in their own empty `graphicsLayer {}` so they do not re-record the card around them; this halved jank in filled and ECG modes on the API 24 tablet.
- Key `remember` on `Card.colorsKey()`, never on `card.segs` (it carries values that change every sample). Use `Float.NaN` for unreadable slots (`Card.level`, `Card.at`), not `Float?`, so draw loops do not box.
- Reuse the existing sweep model (fresh slots `0 until head`, old sweep after, erase gap at the head) when changing the chart.
- Match surrounding code style and comment density. Pixel font `boldpixels` for text.
- `LocalMetricSource` reads `/proc/stat`, which apps cannot read on API 26+. Fine for the API 24 target tablet; use another `MetricSource` beyond that.
- Do not commit `local.properties`, `build/`, `.gradle/`, `.idea/`. `.kotlin/` is not in `.gitignore`: do not commit it either.
