# TEMP and FAN Cards Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a TEMP card (CPU/Chipset/GPU/Disk) and a FAN card (one segment per fan) to the dashboard, fed by hwmon via the PC metrics server.

**Architecture:** `server/metrics-server.js` reads `/sys/class/hwmon` and emits node_exporter-named gauges. `parseProm` collects them into `Prom.temps`/`Prom.fans`; two builders next to `promMem` turn them into `Metric`s that `PrometheusMetricSource` emits and `unreadable()` keeps alive during outages.

**Tech Stack:** Node (zero-dep, `node:test`), Kotlin, JUnit4, Gradle (JDK 17).

**Spec:** `/home/tag/.claude/plans/add-a-fans-speed-curried-wilkinson.md`

## Global Constraints

- Gauge names: `node_hwmon_temp_celsius`, `node_hwmon_fan_rpm`; labels `chip`, `sensor`, `label`.
- TEMP: unit `" C"`, `max = 100f`, big number = hottest segment. FAN: unit `" RPM"`, `max = null`, big number = fastest fan.
- Parse ranges: temps `-50.0..150.0`, fans `0.0..100000.0`; NaN/Inf dropped. Existing ranges unchanged.
- Fan segments capped at 5. Cards always emitted (null value when no data), ids `"temp"` and `"fan"`.
- Match surrounding style and comment density; `Float.NaN` rule is for chart slots, not relevant here.
- Do not commit unless the user asks.

## Review Focus

- Machine with no fans: `fanLines([])` emits only the TYPE line, FAN card reads n/a (not crash, not hidden).
- Machine with no GPU chip: TEMP has no GPU segment and still shows hottest of the rest.
- Sub-zero or absurd temp (`-300`, `1e9`, `NaN`): dropped, not the hottest.
- Two fans with the same label or chip: keys must not collide (fallback `"<chip> <sensor>"`).
- Stacking: chart segments are stacked by `nextCards`; a stack of temps or RPMs would exceed `max`. Only one chart segment (hottest/fastest) is used, per-sensor segments are legend-only.

---

### Task 1: Server temp and fan lines (haiku)

**Files:**
- Modify: `server/metrics-server.js` (add functions, `render()`, `module.exports`)
- Test: `server/metrics-server.test.js`

**Interfaces:**
- Produces: `tempLines(entries): string[]`, `fanLines(entries): string[]`, `readHwmon(root = '/sys/class/hwmon'): {chip: string, sensor: string, label: string, value: number}[]` (temps in degrees C, fans in RPM; entry kind inferred from `sensor` prefix `temp`/`fan`).

- [ ] **Step 1: Write failing tests** in `server/metrics-server.test.js` (import the new functions):
  - `tempLines keeps only known chips` — entries: `{chip:'coretemp',sensor:'temp1',label:'Package id 0',value:45}`, `{chip:'coretemp',sensor:'temp2',label:'Core 0',value:40}`, `{chip:'acpitz',sensor:'temp1',label:'',value:30}`, `{chip:'nvme',sensor:'temp1',label:'Composite',value:35.85}`, `{chip:'nvme',sensor:'temp2',label:'Sensor 1',value:50}`, `{chip:'iwlwifi_1',sensor:'temp1',label:'',value:41}`, `{chip:'amdgpu',sensor:'temp1',label:'edge',value:55}`. Assert output includes `# TYPE node_hwmon_temp_celsius gauge`, `node_hwmon_temp_celsius{chip="coretemp",sensor="temp1",label="Package id 0"} 45`, nvme Composite `35.85`, amdgpu line; and does not include `Core 0`, `Sensor 1`, `iwlwifi`.
  - `fanLines emits every fan, TYPE only when none` — entry `{chip:'nct6775',sensor:'fan1',label:'CPU Fan',value:1450}` yields `node_hwmon_fan_rpm{chip="nct6775",sensor="fan1",label="CPU Fan"} 1450`; `fanLines([])` equals `['# TYPE node_hwmon_fan_rpm gauge']`.
- [ ] **Step 2: Run** `node --test server/` — expected FAIL (`tempLines is not a function`).
- [ ] **Step 3: Implement** `tempLines`/`fanLines` (pure; temp keep rule: coretemp label `Package id 0`, acpitz `temp1`, nvme label `Composite`, chips `amdgpu|nvidia|radeon|nouveau` `temp1`; escape `"` and `\` in label values) and `readHwmon` (each `hwmon*/name`, `temp*_input`/`fan*_input` plus `_label`, temps /1000; skip unreadable files). In `render()`, after the blocks loop, add `try { const e = readHwmon(); out.push(...tempLines(e), ...fanLines(e)); } catch { /* same skip rule */ }`. Add all three to `module.exports`.
- [ ] **Step 4: Run** `node --test server/` — expected all PASS; then `node server/metrics-server.js` shows `node_hwmon_temp_celsius` lines for coretemp/acpitz/nvme and no fan lines besides the TYPE line (Ctrl-C after).

### Task 2: Parse temps and fans into Prom (haiku)

**Files:**
- Modify: `app/src/main/java/tech/gdservices/hwt4bl3tm0n/PrometheusMetricSource.kt` (`Prom`, `parseProm`)
- Test: `app/src/test/java/tech/gdservices/hwt4bl3tm0n/PrometheusTest.kt`

**Interfaces:**
- Produces: `class Prom(..., val temps: Map<String, Float> = emptyMap(), val fans: Map<String, Float> = emptyMap())`. `temps` keyed by `chip` label; `fans` keyed by non-empty `label`, else `"<chip> <sensor>"`.

- [ ] **Step 1: Write failing tests.** Add to `sample` fixture: `node_hwmon_temp_celsius{chip="coretemp",sensor="temp1",label="Package id 0"} 45`, `node_hwmon_temp_celsius{chip="nvme",sensor="temp1",label="Composite"} 35.5`, `node_hwmon_fan_rpm{chip="nct6775",sensor="fan1",label="CPU Fan"} 1450`, `node_hwmon_fan_rpm{chip="nct6775",sensor="fan2",label=""} 900`. In `parsesAll` assert `p.temps["coretemp"] == 45f`, `p.temps["nvme"] == 35.5f`, `p.fans["CPU Fan"] == 1450f`, `p.fans["nct6775 fan2"] == 900f`. In `HostileInputTest` add `hwmonHostileValuesAreDropped`: temp `-300`, `1e9`, `NaN` and fan `-1`, `1e9` produce empty `temps` and `fans`. In `garbageDoesNotThrow` loop assert both maps empty.
- [ ] **Step 2: Run** `JAVA_HOME=<jdk17> ./gradlew :app:testDebugUnitTest --tests '*PrometheusTest*' --tests '*HostileInputTest*'` (in a visible terminal tab, logged to file) — expected FAIL (compile error: no `temps`).
- [ ] **Step 3: Implement.** Add the two defaulted constructor params. In `parseProm`, replace the `max` expression with a per-name `(lo, hi)` range: temp `-50.0..150.0`, fan `0.0..1e5`, others `0.0..existing max`; use `v in lo..hi`. Add a small label helper `promLabel(labels: String, key: String): String` (regex `key="([^"]*)"`, empty when absent). Fill `temps[chip]` / `fans[key]` in the `when`; ignore series with no `chip` label.
- [ ] **Step 4: Run** the same command — expected PASS.

### Task 3: Builders, emit and unreadable (main session)

**Files:**
- Modify: `PrometheusMetricSource.kt` (builders next to `promMem`, `unreadable()`, `emit` at the end of `metrics()`)
- Test: `PrometheusTest.kt`

**Interfaces:**
- Consumes: `Prom.temps`, `Prom.fans` (Task 2); color constants `RED`, `ORANGE`, `GREEN`, `CYAN`, `BLUE`, `PURPLE`, `PINK`, `YELLOW` from `LocalMetricSource.kt`.
- Produces: `internal fun promTemps(t: Map<String, Float>): Metric` and `internal fun promFans(f: Map<String, Float>): Metric`.

- [ ] **Step 1: Write failing tests.**
  - `tempsHottestWinsAndGpuIsOptional`: `promTemps(mapOf("coretemp" to 45f, "acpitz" to 30f, "nvme" to 35f))` has `value == 45f`, `max == 100f`, `unit == " C"`, legend segment names `["CPU","Chipset","Disk"]` (order CPU, Chipset, GPU, Disk); adding `"amdgpu" to 70f` makes value 70f and names include `"GPU"`.
  - `tempsOnlyOneChartSegment`: exactly one segment with `chart == true` and its value equals the metric value.
  - `fansFastestWinsCapsAtFiveAndEmptyIsNull`: `promFans(mapOf("a" to 100f, "b" to 300f))` value 300f, `max == null`, `unit == " RPM"`, one chart segment; six fans produce at most 5 legend segments; `promFans(emptyMap()).value` is null and so is `promTemps(emptyMap()).value`.
- [ ] **Step 2: Run** tests — expected FAIL (unresolved reference).
- [ ] **Step 3: Implement** both builders as `Metric("temp","TEMP",...)` / `Metric("fan","FAN",...)`: legend-only segments (`chart = false`) per sensor with colors CPU RED, Chipset ORANGE, GPU GREEN, Disk CYAN, fans cycling BLUE, PURPLE, CYAN, PINK, YELLOW (fans sorted by key for stable colors), plus one `Segment("max", v, ORANGE|BLUE, chart = true, legend = false)`. Chip→name map: `coretemp`→CPU, `acpitz`→Chipset (comment: generic ACPI zone, best guess), `nvme`→Disk, `amdgpu|nvidia|radeon|nouveau`→GPU. Add `Metric("temp","TEMP",null," C",100f,off=off)` and `Metric("fan","FAN",null," RPM",null,off=off)` to `unreadable()`. Append `promTemps(cur.temps), promFans(cur.fans)` to the `emit(listOf(...))` line.
- [ ] **Step 4: Run** `JAVA_HOME=<jdk17> ./gradlew :app:assembleDebug :app:testDebugUnitTest` (visible tab, `tee` to log, Monitor greps `FAILED|BUILD`) — expected BUILD SUCCESSFUL, all tests PASS.

### Task 4: Fan fixture server and docs (haiku)

**Files:**
- Create: `server/fake-fans.js` (tiny script serving `render()` output plus fixed fan lines on `:9100`, for the manual check only; header comment says so)
- Modify: `AGENTS.md` (Layout bullets for TEMP/FAN in `PrometheusMetricSource.kt` and `metrics-server.js`)

- [ ] **Step 1:** Write `server/fake-fans.js`: requires `./metrics-server`, serves `render() + 'node_hwmon_fan_rpm{chip="nct6775",sensor="fan1",label="CPU Fan"} 1450\nnode_hwmon_fan_rpm{chip="nct6775",sensor="fan2",label="Case Fan"} 900\n'` at `/metrics` on `PORT||9100`.
- [ ] **Step 2:** Add the AGENTS.md lines (one sentence each, same density as neighbours).
- [ ] **Step 3: Verify** `node server/fake-fans.js` then `curl -s localhost:9100/metrics | grep fan_rpm` shows both lines.

### Task 5: Review and tablet check (main session)

- [ ] Dispatch `caveman:cavecrew-reviewer` (haiku) on `git diff`; fix findings.
- [ ] Run `node --test server/` and `./gradlew :app:testDebugUnitTest`; report real output.
- [ ] Per AGENTS.md manual test: with `server/metrics-server.js`, install on tablet, screencap: 6 cards (3x2), TEMP shows CPU/Chipset/Disk, FAN reads `n/a`. Stop it, run `server/fake-fans.js`, screencap: FAN shows CPU Fan 1450 / Case Fan 900. Stop server: cards read n/a and recover. Close tabs and `adb shell am force-stop tech.gdservices.hwt4bl3tm0n`.
