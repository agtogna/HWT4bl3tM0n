# AGENTS.md

Android tablet dashboard (Kotlin, Jetpack Compose). Package `tech.gdservices.hwt4bl3tm0n`, sources in `app/src/main/java/tech/gdservices/hwt4bl3tm0n/`.

## Build and test

Needs JDK 17 (Gradle 8.10.2 rejects newer JDKs) and Android SDK platform 35. See [README.md](README.md).

Before the first build in a session, check that `JAVA_HOME` points to a real JDK 17 (`ls -d` the path, or `$JAVA_HOME/bin/java -version`). The JDK patch version changes, so a hardcoded path can go stale; find the installed one (e.g. `ls -d /home/linuxbrew/.linuxbrew/Cellar/openjdk@17/*`) and use that.

```bash
JAVA_HOME=/path/to/jdk17 ./gradlew :app:assembleDebug :app:testDebugUnitTest
```

`:app:assembleRelease` builds a minified (R8) APK signed with the debug key, for local installs only; install it with `adb install -r app/build/outputs/apk/release/app-release.apk`.

## Manual test (PC server + tablet)

Tablet (SM-T819, API 24) on USB (`adb devices` lists it) and on the same Wi-Fi as this PC. Use two visible terminal tabs:

```bash
node server/metrics-server.js   # tab 1: prints "listening on 0.0.0.0:9117 ...", the first /metrics, then one line per request
JAVA_HOME=/home/linuxbrew/.linuxbrew/Cellar/openjdk@17/17.0.21.1/libexec ./gradlew :app:installDebug 2>&1 | tee <logfile> && adb shell am force-stop tech.gdservices.hwt4bl3tm0n && adb shell am start -n tech.gdservices.hwt4bl3tm0n/.MainActivity   # tab 2
```

- No firewall change needed: Fedora's FedoraWorkstation zone already allows ports 1025+.
- Expect the tablet's IP polling `GET /metrics 200` about every 1 s in tab 1, and live CPU/MEM/DISK/NET cards within about 5 s of launch.
- Read the screen with `adb exec-out screencap -p > shot.png`.
- Server stopped while the app runs: cards read `n/a`, polling backs off 1 s to 30 s, and they recover on their own after a restart.
- Server never up: after 1 minute the scan gives up and the cards read `off`; relaunch the app to scan again. A server once found is kept: screen off and on polls it again without a scan, and scans again only if it fails 3 polls (~7 s) before answering (new DHCP lease).
- Stop everything afterwards: close both tabs and `adb shell am force-stop tech.gdservices.hwt4bl3tm0n`.
- No fan sensors? Run `FAKE_FANS=1 node server/metrics-server.js` in tab 1: same output plus two fake fan lines, for checking the FAN card.
- Server unit tests: `node --test server/`.

## Layout

- `MainActivity.kt`: `Dashboard` grid of `MetricCard`s. Tapping the screen cycles `mode` (filled, ECG, Grafana, slices, data: two big cards, `DataView`, the raw text from `MetricSource.raw` and how it maps to each card; full: `FullView`, every line of `/metrics_full` from `MetricSource.full`, scrolling, only in the cycle when the server answered `/metrics_full`; `wantFull` tells the source the page is on screen).
- Slices mode: Grafana charts without axis labels (`GrafanaChart(labels = false)`), one row of vertical slices in landscape (name, value and unit and legend items one per line) or one column of horizontal strips in portrait (data left, graph right).
- Graph height: in every non-strip layout each card's info block is as tall as the tallest (`infoMax`, px, kept per layout key and saved in the prefs), so graphs have the same height and fill the rest, and mode switches and restarts do not bounce. A layout measured for the first time can jump once.
- `DashboardViewModel.kt`: turns `MetricSource` output into `Card`s holding a ring buffer (`SLOTS` samples, `INTERVAL_S` apart; `head` is the next slot to write, `t` the uptime ms of the newest sample, `seq` the count of samples written so far; `Card.sweep()` = `seq / SLOTS` changes exactly when the head wraps).
- `MetricSource.kt`, `Cpu.kt`: `Metric`, the chart colors and the rate helpers (`cpu`, `diskIo`, `net`). Tests in `app/src/test`.
- `FanControlMetricSource.kt`: default source. Finds `server/metrics-server.js` (zero-dep Node server on the PC, Prometheus text) by scanning the local /24 on :9117 (the FanControl plugin of `METRICS_SCHEMA.md`) once (64 probes at a time, gives up after 1 min: cards read `off`; the address found is kept across activity stops and rescanned after `STALE_FAILS` failed polls with no answer since the resume), then polls it and computes rates from the counters (DISK instead sums the host's `node_disk_*_bytes_per_second` when it serves them: the plugin's disk counters count whole megabytes). The poll fetches `/metrics_layout` once (CRC and layout id checked, `Framed`/`parseFramed`) and then `/metrics_compact` (a changed `L` id refetches the layout; a missing endpoint or bad CRC falls back to plain `/metrics` for `COMPACT_RETRY` polls). `/metrics_full` is asked once per host answer (200 = `full` non-null, the page joins the cycle; 404 or a network error = no page until the host answers again), then fetched only while `wantFull` is on, at once and every `FULL_EVERY` polls, in its own coroutine (a slow body must not delay a sample; after `FULL_STALE_FAILS` failed fetches the page reads `n/a`), with its own 256 KiB cap and 2000 lines; after a drop it keeps polling that address with backoff up to 30 s, emitting an unreadable sample every `INTERVAL_S`. Fetches (`httpGet`) have a 3 s watchdog, a 64 KiB body cap and no redirects; the constructor takes a clock and a fetcher so `PrometheusTest` runs the poll loop without Android. TEMP is the hottest of the temperatures that feed the FanControl curves (`node_fancontrol_curve_source{curve,chip,sensor}` joined to `node_hwmon_temp_celsius` on chip and sensor, one line per curve) and the custom sensors (`chip="mix"`, one line per label; a curve fed by one repeats its value), else (this repo's server) of the CPU, Chip, GPU and Disk chip groups from hwmon (`rawTempKeys` lists the chip/sensor behind each line for the data view colors); FAN has one legend entry per fan (legends of more than 3 items wrap into rows of 3). Both cards are always present and read `n/a` without sensors.
- Data mode (`DataView`): the series-name constants (`CPU`, `TEMP`, ...), `TEMP_NAMES`, `rawColor` and `rawFanKeys` in `FanControlMetricSource.kt` drive the formulas (`SOURCES` in `MainActivity.kt`) and the value colors of the INPUT card: change them together with `parseProm`/`promTemps`/`promFans`. `rawColor` returns null for lines the parser drops; `rawValueColor` (what the views use) falls back to one muted color per metric family (a palette apart from the segment colors) for valid lines no card uses, and the MAPPING numbers without a max take their first segment's color. INPUT lines are capped at 60 lines of 200 chars.
- `server/metrics-server.js`: zero-dep Node Prometheus server on 9117 that follows `METRICS_SCHEMA.md`: `/metrics` (filtered), `/metrics_full` (every temperature, volts, watts, hertz, NIC), `/metrics_layout` and `/metrics_compact` (framed `L<id>`/`C<crc>`), status and `freenode_*` series, `cpu="total"` and `node_cpu_count`, join tables `node_hwmon_sensor_label`, `node_hwmon_chip_names`, `node_disk_info`. Also HELP lines, `node_cpu_load_ratio`/`node_cpu_core_max_load_ratio` and per-drive free/total/rate series (readings at least 1 s apart). The schema's response cache is off by default (`CACHE_SECONDS=1` turns it on: the app's 1 s polls would then often get one body twice and read `n/a`). Not done: `node_disk_power_on_*`, `node_ratio`, `node_other_value`, `node_network` `device` GUID suffixes. Schema 2: `/metrics_layout` keys of series with a `node_hwmon_sensor_label` entry end in `label="..."` (`withLabels`), `/metrics` and `/metrics_full` still use the join table. The app reads `label` from the joined compact lines (`fanKey`), so fans read their label and fall back to `chip sensor` without one; it does not check `freenode_schema_version`. Its hwmon lines (`node_hwmon_temp_celsius`, `node_hwmon_fan_rpm`) feed TEMP and FAN. NET counts only hardware NICs (`/sys/class/net/<dev>/device`), so VPN, bridge and veth bytes are not counted twice. `node_uname_info{nodename=...}` names the PC in the INPUT card. `FAKE_FANS=1` adds two fake fan lines for manual testing only.
- `PixelIcon.kt`: pixelarticons (MIT, see `NOTICE`) as vector drawables `ic_metric_<id>.xml`, drawn next to each card name (`Name` in `MainActivity.kt`); add a metric id to `ICONS` and a drawable to give it an icon.
- `GrafanaChart.kt`: third and fourth (slices) mode, scrolling time series with axes (tap cycles filled, ECG, Grafana, slices); `labels = false` drops the axis labels.
- `Chart.kt`: filled and ECG chart composable; `filled` adds stacked areas, a dashed grid and a lighter outline tint (so the line shows against its own fill), otherwise ECG look. Glow and head dots are shared.

## Conventions

- Charts must stay cheap per frame: cache static and completed content in `graphicsLayer { compositingStrategy = Offscreen }` layers; per frame redraw only the head segment and move the clip. No per-frame allocations.
- A cached layer's draw lambda must not capture the newest `card` unless it should re-record every sample: the completed-samples layer does (once per sample), the old-sweep layer uses the card `OldSweep` (one per metric id, kept in `Dashboard`, so it keeps tracking in Grafana, slices and data mode where no `Chart` is composed) kept from the end of the previous sweep (once per sweep). The per-frame head canvas sits in its own empty `graphicsLayer {}` so it does not re-record the card around it; this halved jank in filled and ECG modes on the API 24 tablet.
- The head (newest segment) is the per-frame cost: never rebuild its `Path`s every frame (the GPU path cache then misses and rasterizes them on the CPU; filled mode went from 70% to 24% janky on the API 24 tablet). Build the full segment once per sample (`HeadCache`) and per frame only move a `clipRect`/`translate` and the dots.
- The shared frame ticker (`rememberFrameTicker`) updates every vsync. Do not throttle it: a 30 fps ticker made the API 24 tablet clock down and raised jank from about 20% to 65% in every mode. Jank on the SM-T819 (30 s `dumpsys gfxinfo`, debug build, 1 s sampling, median of 3): filled 38%, ECG 18%, Grafana 19%, slices 19% (filled was 25% at `53298c5`, 0.5 s sampling; the rise came with `132e2f5`, partly the icons). Re-measure after changing the ticker, the sampling or the head drawing.
- Gradient-shaded head fills are dear per frame: in Grafana mode the newest segment's fills sit in a cached Offscreen layer that only slides (`drawHeadFill`), the glow lines and dots stay in the per-frame head canvas (`drawHead`). A per-frame canvas needs its own `graphicsLayer {}` and the axes an Offscreen layer, or each frame re-records the axes text around it. The same cached fill layer made filled mode worse (47%), so `Chart` keeps its head fill per frame.
- Key `remember` on `Card.colorsKey()`, never on `card.segs` (it carries values that change every sample). Use `Float.NaN` for unreadable slots (`Card.level`, `Card.at`), not `Float?`, so draw loops do not box.
- All three modes share one plot rect (`LEFT/TOP/RIGHT/BOTTOM/INSET` in `GrafanaChart.kt`): `Chart` pads its box to match, so the x axis lines up across modes. Change those, not per-mode margins (`MARGIN` is `Chart`'s own inner margin and must equal `TOP`). Y labels (`yLabels`) are drawn by every mode, the unit only under the 0 tick.
- Axis maximum (`Card.yHi`): grows at once, shrinks by half the unneeded range once per sweep (`nextCards`), never while the buffer is all unreadable. KB/s and MB/s values (legends, max lines, axis) use the best of KB/s, MB/s, GB/s (`rate` in `MainActivity.kt`): the larger unit only above 1000.
- Reuse the existing sweep model (fresh slots `0 until head`, the whole previous sweep kept dimmed underneath by `OldSweep`) when changing the chart.
- Match surrounding code style and comment density. Pixel font `boldpixels` for text.
- Do not commit `local.properties`, `build/`, `.gradle/`, `.idea/`. `.kotlin/` is not in `.gitignore`: do not commit it either.
