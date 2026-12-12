# AGENTS.md

Android tablet dashboard (Kotlin, Jetpack Compose). Package `tech.gdservices.hwt4bl3tm0n`, sources in `app/src/main/java/tech/gdservices/hwt4bl3tm0n/`.

## Build and test

Needs JDK 17 (Gradle 8.10.2 rejects newer JDKs) and Android SDK platform 35. See [README.md](README.md).

Before the first build in a session, check that `JAVA_HOME` points to a real JDK 17 (`ls -d` the path, or `$JAVA_HOME/bin/java -version`). The JDK patch version changes, so a hardcoded path can go stale; find the installed one (Linux: `ls -d /home/linuxbrew/.linuxbrew/Cellar/openjdk@17/*`; Windows: `C:\Program Files\Eclipse Adoptium\jdk-17*`, the default `JAVA_HOME` there may be a newer JRE, so set it per command) and use that. The Linux paths below (`JAVA_HOME`, Fedora firewall, `adb` from a bash tab) do not apply as written on Windows; the Android SDK setup is in [README.md](README.md).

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

- `MainActivity.kt`: `Dashboard` grid of `MetricCard`s (CPU and MEM show their shares as a bar under the title; DISK and NET, `Metric.meter`, a bar of the current read and write against the chart's axis maximum, `Card.yMax()`). Tapping the screen cycles `mode` (filled, ECG, Grafana, slices, data: two big cards, `DataView`, the raw text from `MetricSource.raw` and how it maps to each card; full: `FullView`, every line of `/metrics_full` from `MetricSource.full`, scrolling, only in the cycle when the server answered `/metrics_full`; `wantFull` tells the source the page is on screen).
- Slices mode: Grafana charts without axis labels (`GrafanaChart(labels = false)`), one row of vertical slices in landscape (name, value and unit and legend items one per line) or one column of horizontal strips in portrait (data left, graph right).
- Graph height: in every non-strip layout each card's info block is as tall as the tallest of its grid row (`infoMax`, px, one saved value per layout and row, used only while the row holds the same cards), so the graphs of a row have the same height and fill the rest, rows with less info keep no gap, and mode switches and restarts do not bounce. A layout measured for the first time can jump once.
- `DashboardViewModel.kt`: turns `MetricSource` output into `Card`s holding a ring buffer (`SLOTS` samples, `INTERVAL_S` apart; `head` is the next slot to write, `t` the uptime ms of the newest sample, `seq` the count of samples written so far; `Card.sweep()` = `seq / SLOTS` changes exactly when the head wraps).
- `CardStore.kt`: saves every card's ring buffer to `files/cards.bin` and loads it back at start as an old sweep (`asOldSweep`), so a restart keeps the history. `CardOrder.kt`: the user's card order (ids, saved in prefs) and the swap of two cards.
- `MetricSource.kt`, `Cpu.kt`: `Metric`, the chart colors and the rate helpers (`cpu`, `diskIo`, `net`). Tests in `app/src/test`.
- `FanControlMetricSource.kt`: default source, polls the PC's Prometheus text server (`server/metrics-server.js`, zero-dep Node, or the FanControl plugin of `METRICS_SCHEMA.md`) and computes rates from the counters. The constructor takes a clock and a fetcher so `PrometheusTest` runs the poll loop without Android. Fetches (`httpGet`) have a 3 s watchdog, a 64 KiB body cap and no redirects.
  - Finding the host: asks the last host that answered (`last_host` in the prefs, `onFound`) alone for 1 s (`REMEMBERED_MS`) first when it is on the current /24, else scans the local /24 on :9117 once (64 probes at a time, gives up after 1 min: cards read `off`). The address found is kept across activity stops and rescanned after `STALE_FAILS` failed polls with no answer since the resume. After a drop it keeps polling that address with backoff up to 30 s, emitting an unreadable sample every `INTERVAL_S`.
  - Polling: fetches `/metrics_layout` once (CRC and layout id checked, `Framed`/`parseFramed`) and then `/metrics_compact` (a changed `L` id refetches the layout; a missing endpoint or bad CRC falls back to plain `/metrics` for `COMPACT_RETRY` polls). DISK instead sums the host's `node_disk_*_bytes_per_second` when it serves them: the plugin's disk counters count whole megabytes.
  - `/metrics_full`: asked once per host answer (200 = `full` non-null, the page joins the cycle; 404 or a network error = no page until the host answers again), then fetched only while `wantFull` is on, at once and every `FULL_EVERY` polls. It runs in its own coroutine (a slow body must not delay a sample), has its own 256 KiB cap and 2000 lines, and after `FULL_STALE_FAILS` failed fetches the page reads `n/a`.
  - TEMP: the hottest of the temperatures that feed the FanControl curves (`node_fancontrol_curve_source{curve,chip,sensor}` joined to `node_hwmon_temp_celsius` on chip and sensor, one line per curve) and the custom sensors (`chip="mix"`, one line per label; a curve fed by one repeats its value), else (this repo's server) of the CPU, Chip, GPU and Disk chip groups from hwmon (`rawTempKeys` lists the chip/sensor behind each line for the data view colors). A drive's Warning/Critical temperature limits are never read as temperatures.
  - Legends: FAN has one entry per fan, TEMP one per curve and custom sensor, at most `MAX_LEGEND` (12) each. More than 3 items wrap into rows of 3 (2 in the horizontal strips); a long name is cut and its value kept. Both cards are always present and read `n/a` without sensors.
- Data mode (`DataView`): the series-name constants (`CPU`, `TEMP`, ...), `TEMP_NAMES`, `rawColor`, `rawFanKeys` and `rawTempKeys` (the chip/sensor behind each TEMP line, in legend order, one per name like `promTemps`) in `FanControlMetricSource.kt` drive the formulas (`SOURCES` in `MainActivity.kt`) and the value colors of the INPUT card: change them together with `parseProm`/`promTemps`/`promFans`. `rawColor` returns null for lines the parser drops; `rawValueColor` (what the views use) falls back to one muted color per metric family (a palette apart from the segment colors) for valid lines no card uses, and the MAPPING numbers without a max take their first segment's color. INPUT lines are capped at 150 lines of 200 chars (the FanControl plugin serves about 100).
- `server/metrics-server.js`: zero-dep Node Prometheus server on 9117 that follows `METRICS_SCHEMA.md` (a copy of the schema from the fancontrolPromServer repo; the GPU series and the HEAD/405/413/503 handling it describes are not implemented here): `/metrics` (filtered), `/metrics_full` (every temperature, volts, watts, hertz, NIC), `/metrics_layout` and `/metrics_compact` (framed `L<id>`/`C<crc>`), status and `freenode_*` series, `cpu="total"` and `node_cpu_count`, join tables `node_hwmon_sensor_label`, `node_hwmon_chip_names`, `node_disk_info`. Also HELP lines, `node_cpu_load_ratio`/`node_cpu_core_max_load_ratio` and per-drive free/total/rate series (readings at least 1 s apart). The schema's response cache is off by default (`CACHE_SECONDS=1` turns it on: the app's 1 s polls would then often get one body twice and read `n/a`). Not done: `node_disk_power_on_*`, `node_ratio`, `node_other_value`, `node_network` `device` GUID suffixes. Schema 2: `/metrics_layout` keys of series with a `node_hwmon_sensor_label` entry end in `label="..."` (`withLabels`), `/metrics` and `/metrics_full` still use the join table. The app reads `label` from the joined compact lines (`fanKey`), so fans read their label and fall back to `chip sensor` without one; it does not check `freenode_schema_version`. Its hwmon lines (`node_hwmon_temp_celsius`, `node_hwmon_fan_rpm`) feed TEMP and FAN. NET counts only hardware NICs (`/sys/class/net/<dev>/device`), so VPN, bridge and veth bytes are not counted twice. `node_uname_info{nodename=...}` names the PC in the INPUT card. `FAKE_FANS=1` adds two fake fan lines for manual testing only.
- `PixelIcon.kt`: pixelarticons (MIT, see `NOTICE`) as vector drawables `ic_metric_<id>.xml`, drawn next to each card name (`Name` in `MainActivity.kt`); add a metric id to `ICONS` and a drawable to give it an icon.
- `GrafanaChart.kt`: third and fourth (slices) mode, scrolling time series with axes (tap cycles filled, ECG, Grafana, slices); `labels = false` drops the axis labels.
- `Chart.kt`: filled and ECG chart composable; `filled` adds stacked areas, a dashed grid and a lighter outline tint (so the line shows against its own fill), otherwise ECG look. Glow and tip dots (in the line color) are shared.

## Conventions

- Charts are drawn only when a sample arrives (1 s): nothing animates in between, so there is no frame ticker, no glide and no per-frame canvas. The idle app CPU is 3% against 18% for the old 60 fps glide and 8% at 15 to 30 fps (SM-T819, `top`, filled mode; the `dumpsys gfxinfo` jank percentage is misleading for this: it counts the share of drawn frames over the deadline, so a build that draws 30 frames in 30 s reads 100%). Keep every draw per sample cheap, and do not reintroduce a per-vsync tick.
- A cached layer's draw lambda must not capture the newest `card` unless it should re-record every sample. Only the grid (on scale change) and the old sweep (`OldSweep`, one per metric id, kept in `Dashboard`, so it keeps tracking in Grafana, slices and data mode where no `Chart` is composed; once per sweep) are in `graphicsLayer { compositingStrategy = Offscreen }` layers; the current samples and their tip dots are one plain canvas.
- Draw with GPU primitives, never `drawPath`: Android 7's renderer rasterises every path on the CPU and uploads it as a texture (117 uploads, about 45 ms, per sample for the dashboard's 20 lines and fills). `Gpu.kt`: strokes are `drawLines` segments (`Strokes`, `drawSegments`: the glow and the dimmed old-sweep line are butt-capped and not antialiased so translucent quads do not double up, only the opaque line is round) and fills are `drawBitmapMesh` strips with per-vertex colors (`Strip`; Grafana's top-down fade is a gradient the vertex colors reproduce exactly). Both reuse their buffers: no allocation per draw.
- Key `remember` on `Card.colorsKey()`, never on `card.segs` (it carries values that change every sample). Use `Float.NaN` for unreadable slots (`Card.level`, `Card.at`), not `Float?`, so draw loops do not box.
- All three modes share one plot rect (`LEFT/TOP/RIGHT/BOTTOM/INSET` in `GrafanaChart.kt`): `Chart` pads its box to match, so the x axis lines up across modes. Change those, not per-mode margins (`MARGIN` is `Chart`'s own inner margin and must equal `TOP`). Y labels (`yLabels`) are drawn by every mode, the unit only under the 0 tick.
- Axis maximum (`Card.yHi`): grows at once, shrinks by half the unneeded range once per sweep (`nextCards`), never while the buffer is all unreadable. KB/s and MB/s values (legends, max lines, axis) use the best of KB/s, MB/s, GB/s (`rate` in `MainActivity.kt`): the larger unit only above 1000.
- Reuse the existing sweep model (fresh slots `0 until head`, the whole previous sweep kept dimmed underneath by `OldSweep`) when changing the chart.
- Match surrounding code style and comment density. Pixel font `boldpixels` for text.
- Do not commit `local.properties`, `build/`, `.gradle/`, `.idea/`, `.kotlin/` (all in `.gitignore`).
