# PC Metrics over HTTP (Prometheus PoC) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. On first step, copy this file to `docs/superpowers/plans/2026-11-18-pc-metrics-prometheus.md` and the Design section to `docs/superpowers/specs/2026-11-18-pc-metrics-prometheus-design.md`.

**Goal:** A local Node.js server exports this PC's CPU/MEM/DISK/NET in Prometheus text format over unauthenticated HTTP; the tablet app reads it instead of its own `/proc`.

**Architecture:** Server is a stateless `/proc` reader exporting node_exporter-style cumulative counters. App `PrometheusMetricSource` implements the existing `MetricSource`, computes rates from successive polls (same math as `LocalMetricSource`), and emits the same `Metric`s, so `DashboardViewModel`/charts are untouched.

**Tech Stack:** Node.js (no npm deps, built-in `node:test`), Kotlin, JUnit, `HttpURLConnection`.

**Spec:** Design section below (user decisions: same-LAN access, hardcoded URL constant, no auth).

## Design
- Intent: show live PC stats on the tablet dashboard; PoC, trusted LAN.
- Non-goals: auth/TLS, settings UI, SD card card for the PC, non-Linux server, Prometheus scraping features beyond `/metrics`.
- Approaches: (a) server exports counters, app computes rates **(chosen)**; (b) server computes rates (stateful, couples to app poll interval); (c) settings screen for host (more than a PoC needs).
- Left to builder: parser internals, timeouts (~1 s), file layout inside the files named below.

## Global Constraints
- Server: `GET /metrics`, `Content-Type: text/plain; version=0.0.4`, bind `0.0.0.0`, port `9100` (env `PORT`); other paths 404. Node only, zero npm deps.
- Series names (exact): `node_cpu_seconds_total{mode}` (modes `user,nice,system,idle,iowait,irq,softirq,steal`, jiffies/100), `node_memory_{MemTotal,MemFree,MemAvailable,Buffers,Cached,Slab,KernelStack,PageTables}_bytes` (kB*1024), `node_disk_read_bytes_total{device}` / `node_disk_written_bytes_total{device}` (sectors*512; devices matching `^(sd[a-z]+|vd[a-z]+|nvme\d+n\d+)$`), `node_network_receive_bytes_total{device}` / `node_network_transmit_bytes_total{device}` (skip `lo`). Each has a `# TYPE` line (counter, memory gauge).
- App: minSdk 24, JDK 17; poll every `INTERVAL_S`; on any fetch/parse failure all four metrics get `value = null`.
- Style per AGENTS.md: match surrounding code, comment density, `shortcut:` comments for known limits. Do not commit `local.properties`, `build/`, `.gradle/`, `.idea/`, `.kotlin/`.
- Builds run in a visible terminal tab teed to a logfile; never read whole logs.

## Review Focus
- `/proc/net/dev` line for an interface with a `:` glued to the first counter (`eth0:123`): must still parse.
- Disk partitions (`sda1`, `nvme0n1p1`) and `loop*`/`dm-*`: excluded, so I/O is not double counted.
- Counter goes backwards (server restart / counter reset): rate clamps to 0, never negative.
- Server down / HTTP error / garbage body: all four cards `null`, recover on next good poll.
- First poll has no previous sample: metrics null, not NaN/crash.

## File Structure
- Create `server/metrics-server.js` (server + exported parse/format functions), `server/metrics-server.test.js`
- Create `app/src/main/java/tech/gdservices/hwt4bl3tm0n/PrometheusMetricSource.kt`, test `app/src/test/java/tech/gdservices/hwt4bl3tm0n/PrometheusTest.kt`
- Modify `LocalMetricSource.kt` (hoist helpers), `MainActivity.kt:79`, `AndroidManifest.xml`, `README.md`

### Task 1: Node metrics server

**Files:** Create `server/metrics-server.js`, `server/metrics-server.test.js`

**Interfaces:** Produces `module.exports = { cpuLines(statText), memLines(meminfoText), diskLines(diskstatsText), netLines(netDevText), render() }`; each `*Lines` takes file text, returns `string[]` of exposition lines including `# TYPE`. `render()` reads the 4 `/proc` files and joins. Listen only when `require.main === module`.

- [ ] **Step 1: Write failing tests** (`node:test`, `assert`) with fixture strings:
  - `cpuLines("cpu  100 10 50 1000 5 2 3 0 0 0\ncpu0 ...")` contains `node_cpu_seconds_total{mode="user"} 1`, `{mode="idle"} 10`, `{mode="iowait"} 0.05`, and is built from the aggregate `cpu ` line only.
  - `memLines("MemTotal: 2048 kB\nMemFree: 1024 kB\n...")` contains `node_memory_MemTotal_bytes 2097152`.
  - `diskLines` fixture with `nvme0n1`, `nvme0n1p1`, `loop0`, `sda`: output has `device="nvme0n1"` and `device="sda"` only; `written` uses sector index 9 (*512), `read` index 5.
  - `netLines` fixture incl. `lo:` and `eth0:123 ...` (colon glued): `lo` absent, `eth0` rx/tx parsed (fields 0 and 8).
- [ ] **Step 2:** Run `node --test server/` -> FAIL (module missing).
- [ ] **Step 3:** Implement the functions and the HTTP server in `server/metrics-server.js` per Global Constraints; failed `/proc` read of one file skips that block, does not 500.
- [ ] **Step 4:** `node --test server/` -> PASS. Then `PORT=9101 node server/metrics-server.js &` and `curl -s localhost:9101/metrics | grep -c node_` > 0, `curl -s -o /dev/null -w '%{http_code}' localhost:9101/x` = 404; kill server.
- [ ] **Step 5:** Commit `feat: add node prometheus metrics server`.

### Task 2: Hoist rate helpers + Prometheus parser

**Files:** Modify `LocalMetricSource.kt`; create `PrometheusMetricSource.kt` (parser part), `PrometheusTest.kt`

**Interfaces:**
- Produces (in `LocalMetricSource.kt`, top-level `internal`): `cpu(prev: CpuTimes?, cur: CpuTimes?): Metric`, `diskIo(prev: LongArray?, cur: LongArray?, secs: Float): Metric`, `net(prev: LongArray?, cur: LongArray?, secs: Float): Metric` (bodies moved verbatim from the class; class calls them).
- Produces (in `PrometheusMetricSource.kt`): `internal class Prom(val cpu: CpuTimes?, val memKb: Map<String, Long>, val disk: LongArray?, val net: LongArray?)` and `internal fun parseProm(text: String): Prom`. `cpu` built like `parseCpuLine` (user=user+nice, sys=system+irq+softirq, iowait, total=sum of all modes) in jiffies-equivalent (seconds*100 rounded); `memKb` keyed `MemTotal` etc. in kB (bytes/1024); `disk` = `[sum read bytes/512, sum written bytes/512]`-compatible `[readBytes, writeBytes]` sums; `net` = `[rxBytes, txBytes]` sums; any group absent -> null.

- [ ] **Step 1:** Run `./gradlew :app:testDebugUnitTest` (JDK 17) in a terminal tab -> baseline PASS.
- [ ] **Step 2:** Hoist the three helpers; re-run tests -> PASS (no behavior change). Commit `refactor: hoist metric helpers`.
- [ ] **Step 3: Failing tests** in `PrometheusTest.kt`: `parseProm` on sample text with comments, `{mode="user"}`-style labels, two disks and two nics -> asserts sums, cpu fields, `memKb["MemTotal"]`; missing groups -> null; garbage/empty text -> all null/empty, no throw. Test a counter reset: `diskIo(longArrayOf(100,100), longArrayOf(50,50), 1f).value == 0f` (clamped).
- [ ] **Step 4:** Run tests -> FAIL; implement `parseProm` (line split, skip `#`/blank, regex for `name{k="v",...} value`, reuse `WS` only if useful); run -> PASS.
- [ ] **Step 5:** Commit `feat: parse prometheus text`.

### Task 3: Source, wiring, manifest, docs

**Files:** Modify `PrometheusMetricSource.kt`, `MainActivity.kt:79`, `AndroidManifest.xml`, `README.md`

**Interfaces:** Consumes `parseProm`, `Prom`, `cpu`, `diskIo`, `net`, `INTERVAL_S`, color constants (make the private `const val` colors `internal` if needed). Produces `class PrometheusMetricSource(private val url: String) : MetricSource`.

- [ ] **Step 1:** Implement `metrics(): Flow<List<Metric>>`: loop `delay(INTERVAL_S*1000)`, GET `url` via `HttpURLConnection` (connect/read timeout 1000 ms), `parseProm`, compute cpu/disk/net against previous sample with `SystemClock.elapsedRealtime()` deltas, mem from `memKb` (value `100*(total-avail)/total`, segments sys/run/cache/free with the same formulas and colors as `LocalMetricSource.mem()`, using `MemAvailable`). On exception: emit four null `Metric`s (`Metric("cpu","CPU",null)`, `mem/MEM`, `disk/DISK`/`" MB/s"`/max null, `net/NET`/`" KB/s"`/max null) and clear prev samples. `flowOn(Dispatchers.IO)`. Add `// shortcut: cleartext HTTP, no auth, fixed URL; fine on a trusted LAN, add TLS/config beyond that`.
- [ ] **Step 2:** `MainActivity.kt`: top-level `private const val METRICS_URL = "http://192.168.1.10:9100/metrics"` (placeholder PC LAN IP, comment to edit) and use `PrometheusMetricSource(METRICS_URL)` at line 79.
- [ ] **Step 3:** Manifest: add `<uses-permission android:name="android.permission.INTERNET" />` and `android:usesCleartextTraffic="true"` on `<application>`.
- [ ] **Step 4:** README section: run `node server/metrics-server.js`, open port 9100 (`sudo firewall-cmd --add-port=9100/tcp`), set `METRICS_URL`, note SD card card disappears.
- [ ] **Step 5:** `JAVA_HOME=/path/to/jdk17 ./gradlew :app:assembleDebug :app:testDebugUnitTest` in a terminal tab teed to a logfile, watched by grep monitor for `BUILD SUCCESSFUL|FAILED|error:` -> BUILD SUCCESSFUL.
- [ ] **Step 6:** Manual check: server running, `curl localhost:9100/metrics`; install on tablet (same Wi-Fi, real IP in `METRICS_URL`); cards show live values; stop server -> cards go unreadable; restart -> recover.
- [ ] **Step 7:** Commit `feat: read metrics from PC over prometheus http`.

## Self-review
Spec coverage: server, 4 metrics, rates in app, null on failure, manifest, constant URL, README all mapped. Names consistent across tasks (`parseProm`, `Prom`, `cpu/diskIo/net`). Not verifiable here: tablet manual check (Task 3 step 6) needs the physical device.
