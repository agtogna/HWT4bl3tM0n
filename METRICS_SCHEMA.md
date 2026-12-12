> Copied from [agtogna/fancontrolPromServer](https://github.com/agtogna/fancontrolPromServer) `METRICS_SCHEMA.md` (last changed in commit `00946da`). Edit it there and copy it back; do not diverge. Mentions of `README.md`, `CLAUDE.md`, `MetricsSchemaDocTests` and `promserver.json` refer to that repo. `server/metrics-server.js` here implements only part of it (see `AGENTS.md`), and its response cache is off by default.

# Metrics schema: how to read the data

This document explains how to read what the plugin serves. For install and configuration see `README.md`.
It is kept in step with the code: any change to endpoints, metric names, types, labels, filters or id conventions
updates this file in the same change (see `CLAUDE.md`, and `MetricsSchemaDocTests`, which fails when a metric name or
endpoint is missing here).

Names, labels and units follow node_exporter's contract where it has an equivalent (`node_hwmon_*`, `node_network_*`,
`node_disk_*`, `node_memory_*`, `node_cpu_*`), and use `node_`-prefixed names with base units elsewhere. The plugin listens
on its own port (default **9117**), so its series never mix with a real node_exporter (default 9100): Prometheus gives each
target its own `instance` label.

## 1. Endpoints

All endpoints accept `GET` and `HEAD`, return Prometheus text format (`text/plain; version=0.0.4`), and share one sensor snapshot that
is reused for `CacheSeconds` (default 1 s), as is each endpoint's finished text. Other paths return 404, other methods 405, requests with a body 413, and requests beyond 16 at once 503.

| Path | Sensors | HELP/TYPE | Join tables (`node_hwmon_chip_names`, `node_hwmon_sensor_label`, `node_disk_info`) |
|---|---|---|---|
| `/metrics` | filtered | yes | yes |
| `/metrics_full` | unfiltered | yes | yes |

"Filtered" means `ExcludeTypes`, `ExcludeIds` and `PhysicalNetworkOnly` from `promserver.json` are applied, and
sensors and controls hidden in FanControl are left out. `/metrics_full` ignores all of these.

Two more endpoints are for polling clients, not Prometheus. They carry the filtered samples of `/metrics` (same sensors
and values, without HELP/TYPE lines and join tables; the layout keys add a `label` label) in a small form. They replace the former `/metrics_ids`,
which no longer exists (404):

| Path | Body |
|---|---|
| `/metrics_layout` | the series keys (`name{labels}`), one per line, in sample order. Series that `/metrics` joins to `node_hwmon_sensor_label` (all `node_hwmon_*`, `node_ratio`, `node_other_value`) carry that display name as a last `label` label, e.g. `node_hwmon_fan_rpm{chip="lpc_nct6798d",sensor="fan1",label="Back"}`, so a rename changes the layout id |
| `/metrics_compact` | only the values, one per line, in the same order as the layout |

Both are framed as `L<layout id>` on the first line, the lines, then `C<crc>` on the last. The layout id is the CRC-32 of the
key lines (each followed by `\n`), so one short line says whether the values still match a cached layout. `<crc>` is the CRC-32
(IEEE, as zlib) of every byte before the `C` line. Ids and CRCs are 8 lower-case hex digits. A client fetches the layout once,
polls `/metrics_compact`, and refetches the layout whenever the id changes; it drops any body whose CRC does not match. A
sample is `key + " " + value`, so joining the two bodies line by line gives the sample lines of `/metrics` without the join tables
(apart from the extra `label` label on the keys). `/metrics_compact` stays values only.

Which one to scrape:

- Prometheus: `/metrics`.
- Readable names in the same response: `/metrics`.
- Discovering what exists, or reading sensors the filters hide (voltages, clocks, power, RAM, DIMMs, per-core data, disk
  life): `/metrics_full`.

## 2. Labels

There is no `id` label. A sensor is identified by its `chip` and `sensor` labels (the same pair node_exporter uses for
`node_hwmon_*`), derived from FanControl's/LibreHardwareMonitor's sensor id:

| Id | `chip` | `sensor` |
|---|---|---|
| `/lpc/nct6798d/fan/0` | `lpc_nct6798d` | `fan1` |
| `/lpc/nct6798d/temperature/3` | `lpc_nct6798d` | `temp4` |
| `/amdcpu/0/temperature/2` | `amdcpu_0` | `temp3` |
| `/nvme/2/level/20` | `nvme_2` | `level20` (generic sensors keep class + LHM index) |
| `Mix/MIX` (FanControl custom sensor) | `mix` | `mix` |
| `ADLX/AMD Radeon RX 6750 XT/2560/fan` | `adlx_amd_radeon_rx_6750_xt_2560` | `fan` |

Rules: the id is split at its last two segments (`<chip path>/<class>/<index>`); `chip` is the chip path lower-cased with
anything outside `a-z0-9` turned into `_`. Sensors typed Temperature, RPM, Control, Voltage, Power or Frequency are
numbered from 1 like node_exporter (`temp1`, `fan1`, `pwm1`, `in1`, `power1`, `freq1`, from index + 1); other sensors use
the LHM class and index. An id with no numeric tail uses its last segment as `sensor`. If two ids would produce the same
series the second is dropped. Treat `chip` + `sensor` as the key, and do not rely on the exact spelling across FanControl
updates, because it follows FanControl's ids.

Other labels: `device` (network adapter name, or drive such as `nvme2` / `ahci0`), `package`, `core`, `cpu` (CPU), `type`
(only on `node_other_value`, FanControl's own sensor type), `collector` (status), `chip_name`, `label`, `model` (join
tables; `label` is also the last label of the `/metrics_layout` keys, see section 1).

Join tables, on `/metrics` and `/metrics_full` only:

| Metric | Labels | Gives |
|---|---|---|
| `node_hwmon_chip_names` | `chip`, `chip_name` | the device the chip belongs to (motherboard, CPU, drive model, GPU) |
| `node_hwmon_sensor_label` | `chip`, `sensor`, `label` | the sensor's display name, e.g. `Fan #1`. For FanControl's own temperatures, fans, controls and custom sensors it is the name you gave it in FanControl (e.g. `Back`) when set |
| `node_disk_info` | `device`, `model` | the drive model |

All three always have the value 1. Join them to the data with `* on(chip, sensor) group_left(label)` (or `on(chip)`).

## 3. Sample format

```
node_hwmon_fan_rpm{chip="lpc_nct6798d",sensor="fan1"} 1204
node_hwmon_pwm{chip="lpc_nct6798d",sensor="pwm1"} 88
node_hwmon_sensor_label{chip="lpc_nct6798d",sensor="fan1",label="Fan #1"} 1
node_disk_free_bytes{device="nvme2"} 1.7409317e+12
```

Values are plain decimal numbers. NaN and infinite readings are not exported (the sample is simply absent). A sensor with
no current value is absent too, so absence of a sample is normal and means "no reading right now".

## 4. Metric families

Metric names, types and labels are a frozen contract. Units are base units: seconds, hertz, bytes, volts, watts, degrees
Celsius, ratios 0 to 1. All metrics are gauges except the five counters (CPU time, network and drive lifetime totals), which are
marked **counter**.

### Status

| Metric | Labels | Meaning |
|---|---|---|
| `node_scrape_collector_success` | `collector="fancontrol"` | 1 if the last sensor snapshot succeeded (node_exporter's own status metric) |
| `node_fancontrol_engine_found` | none | 1 if the FanControl engine was located. 0 means the plugin could not find it yet |
| `node_fancontrol_hardware_sensors_available` | none | 1 if FanControl's raw hardware sensor list was reachable. 0 means CPU, memory, disk and network metrics are missing |
| `node_fancontrol_lock_wait_seconds` | none | the plugin's own status sensor, see section 7 |

If `node_fancontrol_engine_found` is 0, no sensor metric is present (the Windows CPU and memory metrics, which do not need the engine, still are). Alert on `node_fancontrol_engine_found == 0` and
`node_scrape_collector_success{collector="fancontrol"} == 0`, not on missing sensors.

### FanControl curves

| Metric | Labels | Meaning |
|---|---|---|
| `node_fancontrol_curve_source` | `curve`, `chip`, `sensor` | one row per FanControl curve that takes a temperature as input (Graph, Linear, Auto and Trigger curves): `curve` is the curve's name in FanControl, and `chip` + `sensor` are the labels of the source temperature's own series (`node_hwmon_temp_celsius`, for a custom sensor such as `Mix/MIX` the `chip="mix"` series). Value always 1. Present on every endpoint, including `/metrics_layout` and `/metrics_compact` |

To show a curve's input temperature, join on `chip` and `sensor`: `node_fancontrol_curve_source{curve="CPU",chip="amdcpu_0",sensor="temp3"}` says the curve CPU reads
`node_hwmon_temp_celsius{chip="amdcpu_0",sensor="temp3"}`. Several curves can share one source (one row each). Mix and Sync curves, which have no temperature source, have no row. A curve hidden
in FanControl has no row on the filtered endpoints. No row is exported either when the source series is itself filtered out (`ExcludeTypes`, `ExcludeIds`, hidden), since there is
nothing to join to. Re-pointing a curve in FanControl changes the row, so the `/metrics_layout` id changes and a polling client refetches the layout.

### Compatibility and schema version (`freenode_`)

These two metrics are the plugin's own and are on every endpoint, including `/metrics_compact` and `/metrics_layout`. A client reads them to check
that it understands the data before using it.

| Metric | Labels | Meaning |
|---|---|---|
| `freenode_schema_version` | none | integer version of this contract (metric names, labels, units). Currently **2** (2: `/metrics_layout` keys gained the `label` label) |
| `freenode_build_info` | `version`, `fancontrol_version`, `schema_version` | plugin version (the `Version` in the project file, currently 2.0.0), version of FanControl's library the plugin runs against, and the schema version again as a label. Always 1 |

Rules: the schema version increases by one on every breaking change to metric names, types, labels or units (never on
additions that leave existing series unchanged). A client written for schema N should refuse or warn when
`freenode_schema_version` is not N. `fancontrol_version` is the version of FanControl's library, so FanControl 0.286 shows as `286.0.0`; it tells you which FanControl build the sensor ids come from, since ids
and the internals the plugin reads can change between FanControl updates.

Example client check: `freenode_schema_version == 2`.

### hwmon (labels `chip`, `sensor`)

| Metric | Unit | FanControl type | Source |
|---|---|---|---|
| `node_hwmon_temp_celsius` | degrees Celsius | Temperature | CPU, GPU, drives, motherboard, FanControl mixes |
| `node_hwmon_fan_rpm` | revolutions per minute | RPM | fan speed sensors |
| `node_hwmon_pwm` | 0 to 255 | Control | fan control outputs (what FanControl is commanding). FanControl's percent x 2.55, like hwmon's `pwmN` |
| `node_hwmon_in_volts` | volts | Voltage | board rails, CPU VID, SVI2 (**hidden by default**, `ExcludeTypes`) |
| `node_hwmon_power_watt` | watts | Power | CPU package and per-core power (**hidden by default**) |
| `node_hwmon_freq_hertz` | hertz | Frequency | clocks that are not a core clock, e.g. bus speed (**hidden by default**) |

`node_hwmon_power_watt` keeps node_exporter's own spelling (`_watt`, not `_watts`).

### CPU

| Metric | Type | Labels | Unit | Meaning |
|---|---|---|---|---|
| `node_cpu_seconds_total` | **counter** | `cpu="total"`, `mode` | seconds | time since boot per mode, **summed over all logical CPUs**; read straight from Windows |
| `node_cpu_count` | gauge | none | CPUs | number of logical CPUs the sum covers (16 on the tested machine) |
| `node_cpu_load_ratio` | gauge | `package` | ratio 0 to 1 | total CPU load (`/<cpu>/<n>/load/0`) |
| `node_cpu_core_max_load_ratio` | gauge | `package` | ratio 0 to 1 | load of the busiest core (`load/1`) |
| `node_cpu_frequency_hertz` | gauge | `package`, `core`, `cpu` | hertz | per-core clock, from sensors named `Core #N` (core = N - 1). **Hidden by default** (Frequency) |

`node_cpu_seconds_total` modes, from Windows' per-CPU `NtQuerySystemInformation` times (one series per mode, no per-CPU
series):

| `mode` | Windows time |
|---|---|
| `user` | user time |
| `system` | kernel time minus idle, DPC and interrupt time |
| `idle` | idle time |
| `irq` | interrupt time |
| `softirq` | DPC time (deferred interrupt work) |

The five modes of the single `cpu="total"` series add up to **N seconds per second**, where N is `node_cpu_count`, because
the times of all logical CPUs are summed. The fraction of the whole machine that is idle is therefore
`rate(node_cpu_seconds_total{mode="idle"}[1m]) / node_cpu_count`, and busy is `1 -` that. Panels that divide one mode by
the sum of all modes need no count. node_exporter's `iowait`, `nice`, `steal` and `guest` modes do not exist on Windows and are
not exported; the interrupt time is the closest thing to "wait". The values come from Windows, not from FanControl or
LibreHardwareMonitor, and can be switched off with `EnableWindowsStats`. Only tested on a 16-CPU machine; above 64 logical CPUs (several
processor groups) the count and sums may cover only one group.

Per-core load (`load/2` and up) is `node_ratio{chip="amdcpu_0",sensor="load2"}` and so on, hidden by default.

### Memory (physical; read straight from Windows, `EnableWindowsStats`)

| Metric | Unit | Meaning |
|---|---|---|
| `node_memory_MemTotal_bytes` | bytes | physical memory installed |
| `node_memory_MemFree_bytes` | bytes | free + zeroed pages only (nothing cached). Left out if Windows refuses the page-list call |
| `node_memory_MemAvailable_bytes` | bytes | free + standby memory that can be used without paging. Used = total - available |
| `node_memory_Cached_bytes` | bytes | Windows system cache (file cache, includes standby pages) |
| `node_memory_Slab_bytes` | bytes | kernel memory: paged + non-paged pool |

The cache includes standby pages, which Windows also counts as available, so used + cache + kernel does not add up to the
total. There is no `Buffers` (Windows has one unified file cache, already in `Cached`), so node_exporter dashboards that compute
"apps" as total - free - buffers - cached - slab show no data. `MemFree` comes from the undocumented
`NtQuerySystemInformation` page-list class (zero + free pages); it needed no elevation on the tested Windows 11. The LibreHardwareMonitor
RAM and virtual memory sensors (`/ram/...`, `/vram/...`) are not turned into these; they appear only as generic
`node_ratio` / `node_other_value` samples with chip `ram` and `vram`, and are hidden by default (`ExcludeIds`).

### GPU (AMD, from FanControl's ADLX session; `EnableGpu`)

FanControl's own sensors for an AMD card are only temperature, fan speed and the fan control. Usage, memory in use, clocks, power and
voltage come from the same ADLX session FanControl holds, read by reflection (`PerformanceMonitor.GetGPUMetrics` under the ADLX
provider's lock, skipped for that scrape if the lock is busy). They use the chip of the card's own fan and control series
(`adlx_<card name>_<id>`), so they join with them. Nothing is exported on a machine without an ADLX source (for example NVIDIA).

| Metric | Unit | Sensor | Shown on `/metrics` |
|---|---|---|---|
| `node_ratio{chip,sensor="usage"}` | ratio 0 to 1 | GPU usage | yes |
| `node_drm_memory_vram_used_bytes{card}` | bytes | GPU memory in use. `card` is the same string as `chip` above. node_exporter's name, but the label is not `card0` | yes |
| `node_hwmon_freq_hertz{sensor="clock"}`, `{sensor="vram_clock"}` | hertz | GPU and memory clock | no (`ExcludeTypes`), `/metrics_full` only |
| `node_hwmon_power_watt{sensor="power"}` | watts | `GPUPower`. The board-power call FanControl uses is not supported on the tested RX 6750 XT and reads 0 | no |
| `node_hwmon_in_volts{sensor="voltage"}` | volts | GPU voltage (ADLX reports millivolts) | no |

Memory total is not exported (the wrapper does not expose it). Tested on one Radeon RX 6750 XT only; at idle the card reports a near-zero core clock (a few MHz)
and a high memory clock, and a single odd memory-clock sample (62 MHz) was seen once under load, so treat the clocks with care. Each scrape also spends up to 50 ms waiting for the ADLX lock, on top of the 500 ms budget for FanControl's other locks.

### Network (physical adapters only on `/metrics`)

| Metric | Type | Labels | Unit |
|---|---|---|---|
| `node_network_receive_bytes_total` | **counter** | `device` | bytes received. Use `rate()` / `increase()` |
| `node_network_transmit_bytes_total` | **counter** | `device` | bytes transmitted |

`device` is the adapter's name. If two adapters share a name, each gets the first part of its GUID appended
(`Realtek 1A2B3C4D`). Speed and utilization are not exported: `rate()` of the counters gives the same values.
With `PhysicalNetworkOnly` (default) virtual adapters, filter layers and WAN miniports are hidden; `/metrics_full`
shows all. Units of the counters were judged from the values and are not confirmed against the adapter.

### Drives (label `device`, e.g. `nvme2`, `ahci0`)

FanControl reports these drive sensors with type `Unsupported`, so they are recognised by id
(`/nvme|ahci|hdd|ssd|atapi/<n>/<class>/<index>`). `device` is the id's kind and number.

| Metric | Type | Unit | Id suffix | Sensor |
|---|---|---|---|---|
| `node_disk_read_bytes_total` | **counter** | bytes | `data/21` | Data Read (NVMe only), lifetime total |
| `node_disk_written_bytes_total` | **counter** | bytes | `data/22` | Data Written, lifetime total |
| `node_disk_free_bytes` | gauge | bytes | `data/31` | Free Space |
| `node_disk_total_bytes` | gauge | bytes | `data/32` | Total Space |
| `node_disk_read_bytes_per_second` | gauge | bytes per second | `throughput/54` | Read Rate |
| `node_disk_write_bytes_per_second` | gauge | bytes per second | `throughput/55` | Write Rate |
| `node_disk_power_on_count` | gauge | count | `factor/23` | Power On Count (hidden by default, `ExcludeIds`) |
| `node_disk_power_on_hours` | gauge | hours | `factor/24` | Power On Hours (hidden by default, `ExcludeIds`) |

The lifetime totals are SMART counters: they do not reset on reboot, unlike node_exporter's since-boot disk counters.
Drive temperatures are `node_hwmon_temp_celsius{chip="nvme_2",...}`. Units were judged from real readings (a 2 TB drive
reports a Total Space of about 2.0e12), not from documentation.

### Everything else

| Metric | Unit | Meaning |
|---|---|---|
| `node_ratio` | ratio 0 to 1 | every sensor FanControl types `UsagePercent`: drive Life, Available Spare, Percentage Used, Used Space, Read/Write/Total Activity, per-core CPU load, RAM usage. Labels `chip`, `sensor` |
| `node_other_value` | none fixed | any sensor no rule above recognises: DIMM timings and capacity, per-core multipliers, GPU details and anything FanControl adds later. Labels `chip`, `sensor`, `type` (FanControl's type, usually `Unsupported`). Read the label from `node_hwmon_sensor_label` to interpret it. Most are hidden by default (`ExcludeIds`) |

## 5. Id conventions

Typical shapes (the first segment tells the source):

| Id shape | Source |
|---|---|
| `/lpc/<chip>/fan/<n>`, `/lpc/<chip>/control/<n>`, `/lpc/<chip>/temperature/<n>` | motherboard Super I/O (fans, fan outputs, board temperatures) |
| `/amdcpu/<n>/...`, `/intelcpu/<n>/...` | CPU: `load/0` total, `load/1` busiest core, `load/2+` per core, `temperature/*`, `clock/*`, `power/*`, `voltage/*`, `factor/*` |
| `/ram/...`, `/vram/...`, `/memory/dimm/<n>/...` | RAM, page file, DIMM SPD data |
| `/nvme/<n>/...`, `/ahci/<n>/...`, `/hdd/<n>/...` | drives: `temperature/*`, `level/*` (life, spare), `load/*` (space, activity), `data/*`, `throughput/*`, `factor/*` |
| `/nic/%7B<guid>%7D/...` | network adapters |
| `ADLX/<gpu>/<n>/...` | AMD GPU through ADLX (fan, control, temperatures) |
| `Mix/...`, `DisksMix/...` and other custom names | FanControl custom sensors |
| `PromServer/PromServer/SnapshotLatencyMaxMs` | the plugin's own status sensor |

Ids change if a sensor or control is renamed or if its source changes in FanControl, and `chip` and `sensor` change with
them. Do not build alerts on `chip_name` or `label`; use `chip` and `sensor`.

## 6. What is hidden by default

Hidden from `/metrics`, present in `/metrics_full`:

| Setting | Default | Hides |
|---|---|---|
| `ExcludeTypes` | `Voltage`, `Frequency`, `Power` | every sensor of those FanControl types, i.e. all of `node_hwmon_in_volts`, `node_hwmon_power_watt`, `node_hwmon_freq_hertz` and `node_cpu_frequency_hertz` |
| `PhysicalNetworkOnly` | true | virtual network adapters and filter layers |
| `ExcludeIds` | six id patterns | per-core CPU load and multipliers (`load/2+`, `factor/*`), RAM, page file and DIMM data, and disk Life, Available Spare (+ Threshold), Percentage Used, Power On Count, Power On Hours |
| hidden in FanControl | always | controls, fan speeds, temperatures and custom sensors the user hid in FanControl (`IsHidden`), and the raw hardware sensor with the same id. Not a `promserver.json` setting: hide or unhide in FanControl |

Change the settings in `promserver.json` next to the plugin DLL, then restart FanControl. FanControl's plugin API has no
settings screen.

## 7. The plugin's own status sensor

`node_fancontrol_lock_wait_seconds` is the longest time, in seconds, that acquiring FanControl's engine lock took over the
snapshots of the last 60 seconds. FanControl's sensor list shows it as *PromServer max engine lock wait (ms)* (id
`PromServer/SnapshotLatencyMaxMs`, which FanControl exports as `PromServer/PromServer/SnapshotLatencyMaxMs`).

One sample is recorded per snapshot built for a scrape, so there are none while nothing scrapes, and at most one per second
with the 1 s cache. Older samples are dropped, so a spike clears a minute later. A value of 0.5 means a snapshot timed out
waiting (the engine was busy; a failed wait is recorded as the whole 0.5 s scrape budget); 0 to a few milliseconds is
normal. In FanControl's own UI the value is in milliseconds, shown with a degree sign because it is registered as a
temperature sensor.

## 8. Freshness

Values are read from FanControl's engine when a request arrives, and the same snapshot is reused for `CacheSeconds`
(default 1 s) across requests and endpoints, and each endpoint's finished text is reused for the same time. In the worst
case a rendered text is built from a snapshot that is almost one `CacheSeconds` old, so a value can be up to twice `CacheSeconds`
old, plus FanControl's own update cycle (a second or two). Scrape no faster than once per second.

## 9. Example queries

```promql
# fan speeds with their names
node_hwmon_fan_rpm * on(chip, sensor) group_left(label) node_hwmon_sensor_label

# hottest temperature right now
max(node_hwmon_temp_celsius)

# network throughput per adapter in bits per second
rate(node_network_receive_bytes_total[1m]) * 8

# plugin health
node_fancontrol_engine_found == 0 or node_scrape_collector_success{collector="fancontrol"} == 0

# one drive's free space as a fraction
node_disk_free_bytes{device="nvme2"} / node_disk_total_bytes{device="nvme2"}
```
