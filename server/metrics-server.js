// Exports this PC's /proc stats as Prometheus text for the tablet dashboard.
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');

const SCHEMA_VERSION = 2; // METRICS_SCHEMA.md
const VERSION = '1.0.0';
const CPUS = os.cpus().length;
// METRICS_SCHEMA.md answers from a snapshot reused for CacheSeconds (default 1 s). Off here (0): the app polls every 1 s, and two polls on one cached body read as a CPU delta of 0.
const CACHE_MS = (Number(process.env.CACHE_SECONDS) || 0) * 1000;

const CPU_MODES = ['user', 'nice', 'system', 'idle', 'iowait', 'irq', 'softirq', 'steal'];
const MEM_KEYS = ['MemTotal', 'MemFree', 'MemAvailable', 'Buffers', 'Cached', 'Slab', 'KernelStack', 'PageTables'];
const DISK_RE = /^(sd[a-z]+|vd[a-z]+|nvme\d+n\d+)$/;

// shortcut: assumes USER_HZ=100, true on Linux x86/arm; read sysconf(CLK_TCK) if it ever differs.
function cpuLines(text) {
  const f = text.split('\n').find((l) => l.startsWith('cpu ')).trim().split(/\s+/).slice(1);
  return [
    '# TYPE node_cpu_seconds_total counter',
    ...CPU_MODES.map((m, i) => `node_cpu_seconds_total{cpu="total",mode="${m}"} ${Number(f[i]) / 100}`),
    '# TYPE node_cpu_count gauge',
    `node_cpu_count ${CPUS}`,
  ];
}

function memLines(text) {
  const kb = {};
  for (const l of text.split('\n')) {
    const m = /^(\w+):\s+(\d+)/.exec(l);
    if (m) kb[m[1]] = Number(m[2]);
  }
  return MEM_KEYS.filter((k) => k in kb).flatMap((k) => [
    `# TYPE node_memory_${k}_bytes gauge`,
    `node_memory_${k}_bytes ${kb[k] * 1024}`,
  ]);
}

// Series that need two readings (loads, rates) keep the last one per key, at least 1 s old, so a fast poller does not read a window of a few ms.
const last = new Map();
function window(key, now, vals, zero = null) { // -> [reading to compare with, seconds since it]; zero: the baseline of the first call (default: this reading, a zero window)
  let p = last.get(key) ?? { base: { t: now, vals: zero ?? vals }, cur: { t: now, vals } };
  if (now - p.cur.t >= 1000) p = { base: p.cur, cur: { t: now, vals } };
  last.set(key, p);
  return [p.base.vals, (now - p.base.t) / 1000];
}

// node_cpu_load_ratio / node_cpu_core_max_load_ratio: busy share since the previous reading (since boot on the first)
function loadLines(text, now = Date.now()) {
  const cpus = text.split('\n').filter((l) => /^cpu\d* /.test(l)).map((l) => l.trim().split(/\s+/).slice(1, 9).map(Number));
  const busy = (c, p) => { const dt = c.reduce((a, v, i) => a + v - p[i], 0); return dt > 0 ? Math.min(1, Math.max(0, 1 - (c[3] + c[4] - p[3] - p[4]) / dt)) : 0; };
  const zero = [0, 0, 0, 0, 0, 0, 0, 0];
  const w = cpus.map((c, i) => busy(c, window(`load${i}`, now, c, zero)[0]));
  if (!w.length) return [];
  return ['# TYPE node_cpu_load_ratio gauge', `node_cpu_load_ratio{package="0"} ${w[0]}`,
    '# TYPE node_cpu_core_max_load_ratio gauge', `node_cpu_core_max_load_ratio{package="0"} ${Math.max(0, ...w.slice(1))}`];
}

// node_disk_read_bytes_per_second / node_disk_write_bytes_per_second from the lifetime counters
function diskRateLines(text, now = Date.now()) {
  const rd = [], wr = [];
  for (const l of text.split('\n')) {
    const f = l.trim().split(/\s+/);
    if (!DISK_RE.test(f[2] || '')) continue;
    const v = [Number(f[5]) * 512, Number(f[9]) * 512];
    const [p, dt] = window(`disk${f[2]}`, now, v);
    rd.push(`node_disk_read_bytes_per_second{device="${f[2]}"} ${dt > 0 ? Math.max(0, (v[0] - p[0]) / dt) : 0}`);
    wr.push(`node_disk_write_bytes_per_second{device="${f[2]}"} ${dt > 0 ? Math.max(0, (v[1] - p[1]) / dt) : 0}`);
  }
  return ['# TYPE node_disk_read_bytes_per_second gauge', ...rd, '# TYPE node_disk_write_bytes_per_second gauge', ...wr];
}

// node_disk_free_bytes / node_disk_total_bytes: the mounted filesystems of each whole disk's partitions, summed
function diskSpaceLines(mounts, statfs = (m) => fs.statfsSync(m)) {
  const per = new Map(), seen = new Set();
  for (const l of mounts.split('\n')) {
    const [src, mp] = l.split(' ');
    const m = /^\/dev\/((?:sd[a-z]+|vd[a-z]+|nvme\d+n\d+))(?:p?\d+)?$/.exec(src || '');
    if (!m || seen.has(src)) continue;
    seen.add(src);
    try { const st = statfs(mp.replace(/\\040/g, ' ')); const d = per.get(m[1]) ?? [0, 0]; per.set(m[1], [d[0] + st.bavail * st.bsize, d[1] + st.blocks * st.bsize]); } catch { /* unmounted or denied: skip */ }
  }
  return ['# TYPE node_disk_free_bytes gauge', ...[...per].map(([d, v]) => `node_disk_free_bytes{device="${d}"} ${v[0]}`),
    '# TYPE node_disk_total_bytes gauge', ...[...per].map(([d, v]) => `node_disk_total_bytes{device="${d}"} ${v[1]}`)];
}

// node_disk_info{device,model} join table (METRICS_SCHEMA.md); drives without a model file are left out
function diskInfoLines(text, readModel = (dev) => { try { return fs.readFileSync(`/sys/block/${dev}/device/model`, 'utf8').trim(); } catch { return ''; } }) {
  const devs = text.split('\n').map((l) => l.trim().split(/\s+/)[2] || '').filter((d) => DISK_RE.test(d));
  return ['# TYPE node_disk_info gauge', ...devs.map((d) => [d, readModel(d)]).filter(([, m]) => m).map(([d, m]) => `node_disk_info{device="${d}",model="${esc(m)}"} 1`)];
}

function diskLines(text) {
  const rd = [], wr = [];
  for (const l of text.split('\n')) {
    const f = l.trim().split(/\s+/);
    if (!DISK_RE.test(f[2] || '')) continue;
    rd.push(`node_disk_read_bytes_total{device="${f[2]}"} ${Number(f[5]) * 512}`);
    wr.push(`node_disk_written_bytes_total{device="${f[2]}"} ${Number(f[9]) * 512}`);
  }
  return ['# TYPE node_disk_read_bytes_total counter', ...rd, '# TYPE node_disk_written_bytes_total counter', ...wr];
}

// Virtual devices (VPN tunnels, bridges, veth) carry the same bytes as the NIC under them, so only devices backed by hardware count.
const physicalNic = (dev) => fs.existsSync(`/sys/class/net/${dev}/device`);

function netLines(text, isPhysical = physicalNic) {
  const rx = [], tx = [];
  for (const l of text.split('\n')) {
    const i = l.indexOf(':');
    if (i < 0) continue;
    const dev = l.slice(0, i).trim();
    if (dev === 'lo' || !isPhysical(dev)) continue;
    const f = l.slice(i + 1).trim().split(/\s+/);
    rx.push(`node_network_receive_bytes_total{device="${dev}"} ${f[0]}`);
    tx.push(`node_network_transmit_bytes_total{device="${dev}"} ${f[8]}`);
  }
  return ['# TYPE node_network_receive_bytes_total counter', ...rx, '# TYPE node_network_transmit_bytes_total counter', ...tx];
}

// Only the sensors that matter on the dashboard; other hwmon temps are noise.
const TEMP_KEEP = (e) =>
  (e.chip === 'coretemp' && e.label === 'Package id 0') ||
  (e.chip === 'acpitz' && e.sensor === 'temp1') ||
  (e.chip === 'nvme' && e.label === 'Composite') ||
  (/^(amdgpu|nvidia|radeon|nouveau)$/.test(e.chip) && e.sensor === 'temp1');

// the app's label parser stops at the first } and a newline ends the line, so neither can pass through
const esc = (s) => s.replace(/[\\"]/g, '\\$&').replace(/[\r\n]/g, ' ').replace(/}/g, ')');
const hwmonLabels = (e) => `chip="${esc(e.chip)}",sensor="${e.sensor}"`; // names go through node_hwmon_sensor_label, as METRICS_SCHEMA.md says

function tempLines(entries, full = false) {
  return ['# TYPE node_hwmon_temp_celsius gauge',
    ...entries.filter((e) => e.sensor.startsWith('temp') && (full || TEMP_KEEP(e))).map((e) => `node_hwmon_temp_celsius{${hwmonLabels(e)}} ${e.value}`)];
}

function fanLines(entries) {
  return ['# TYPE node_hwmon_fan_rpm gauge',
    ...entries.filter((e) => e.sensor.startsWith('fan')).map((e) => `node_hwmon_fan_rpm{${hwmonLabels(e)}} ${e.value}`)];
}

// pwm (the fan outputs) is always served; volts, watts and hertz only on /metrics_full (the schema hides them by default)
const OTHER = { pwm: ['node_hwmon_pwm', true], in: ['node_hwmon_in_volts', false], power: ['node_hwmon_power_watt', false], freq: ['node_hwmon_freq_hertz', false] };
const kindOf = (sensor) => /^[a-z]+/.exec(sensor)[0];
function otherLines(entries, full = false) {
  const out = [];
  for (const [kind, [name, always]] of Object.entries(OTHER)) {
    if (!always && !full) continue;
    const es = entries.filter((e) => kindOf(e.sensor) === kind);
    if (es.length) out.push(`# TYPE ${name} gauge`, ...es.map((e) => `${name}{${hwmonLabels(e)}} ${e.value}`));
  }
  return out;
}

const DIV = { temp: 1000, fan: 1, in: 1000, power: 1e6, freq: 1, pwm: 1 }; // sysfs milli-degrees, mV, uW
// Unreadable files are skipped, not thrown: a sensor vanishing must not crash the server.
function readHwmon(root = '/sys/class/hwmon') {
  const read = (p) => { try { return fs.readFileSync(p, 'utf8').trim(); } catch { return null; } };
  const out = [];
  for (const dir of fs.readdirSync(root)) {
    try {
      const chip = read(`${root}/${dir}/name`);
      if (chip === null) continue;
      for (const f of fs.readdirSync(`${root}/${dir}`)) {
        const m = /^((temp|fan|in|power|freq)\d+)_input$/.exec(f) || /^((pwm)\d+)$/.exec(f);
        const raw = m && read(`${root}/${dir}/${f}`);
        if (raw === null || raw === '') continue;
        const value = Number(raw) / DIV[m[2]];
        if (!Number.isFinite(value)) continue;
        out.push({ chip, sensor: m[1], label: read(`${root}/${dir}/${m[1]}_label`) ?? '', value });
      }
    } catch { /* skip this hwmon device */ }
  }
  return out;
}

// shortcut: sysfs is re-read at most once a second, fine for one or two pollers; share it per request beyond that.
let hwCache = { t: 0, v: [] };
function hwmon() {
  if (Date.now() - hwCache.t > 1000) hwCache = { t: Date.now(), v: readHwmon() };
  return hwCache.v;
}

const spikes = [{ until: 0, rpm: 0 }, { until: 0, rpm: 0 }]; // FAKE_FANS only
function spike(i) { // ~3% chance per request (about every 33 s per fan at the app's 1 s poll) to start a 1-5 s spike
  const s = spikes[i], now = Date.now();
  if (now >= s.until && Math.random() < 0.03) { s.until = now + 1000 + Math.random() * 4000; s.rpm = 100 + Math.random() * 2200; }
  return now < s.until ? Math.round(s.rpm) : null;
}

// join tables of METRICS_SCHEMA.md: the sensor's display name (only for sensors that have one) and the device a chip belongs to
function labelLines(entries) {
  return ['# TYPE node_hwmon_sensor_label gauge',
    ...entries.filter((e) => e.label).map((e) => `node_hwmon_sensor_label{chip="${esc(e.chip)}",sensor="${e.sensor}",label="${esc(e.label)}"} 1`)];
}
function chipNameLines(entries) { // the hwmon name file is the only device name sysfs gives, so chip_name = chip
  return ['# TYPE node_hwmon_chip_names gauge',
    ...[...new Set(entries.map((e) => e.chip))].map((c) => `node_hwmon_chip_names{chip="${esc(c)}",chip_name="${esc(c)}"} 1`)];
}

const JOIN = /^(node_hwmon_chip_names|node_hwmon_sensor_label|node_disk_info)[{ ]/;

// full: /metrics_full, nothing filtered (every temperature, volts, watts, hertz, every network device)
function lines(full = false) {
  const blocks = [['/proc/stat', cpuLines], ['/proc/stat', loadLines], ['/proc/meminfo', memLines], ['/proc/diskstats', diskLines], ['/proc/diskstats', diskRateLines], ['/proc/mounts', diskSpaceLines], ['/proc/net/dev', full ? (t) => netLines(t, () => true) : netLines]];
  const out = [];
  let hot = 30, hw = [], hwOk = 1;
  try { hw = hwmon(); } catch { hwOk = 0; } // same skip rule as the blocks below
  const shown = hw.filter((e) => full || kindOf(e.sensor) === 'fan' || OTHER[kindOf(e.sensor)]?.[1] || (kindOf(e.sensor) === 'temp' && TEMP_KEEP(e)));
  // status and version first, then samples, join tables last (the order of /metrics_layout is the order of the samples)
  out.push('# TYPE node_scrape_collector_success gauge', `node_scrape_collector_success{collector="fancontrol"} ${hwOk}`,
    '# TYPE node_fancontrol_engine_found gauge', 'node_fancontrol_engine_found 1', // this server is the engine
    '# TYPE node_fancontrol_hardware_sensors_available gauge', `node_fancontrol_hardware_sensors_available ${hwOk}`,
    '# TYPE node_fancontrol_lock_wait_seconds gauge', 'node_fancontrol_lock_wait_seconds 0',
    '# TYPE freenode_schema_version gauge', `freenode_schema_version ${SCHEMA_VERSION}`,
    '# TYPE freenode_build_info gauge', `freenode_build_info{version="${VERSION}",fancontrol_version="",schema_version="${SCHEMA_VERSION}"} 1`, // no FanControl behind this server: empty version
    // which machine this is, shown as a raw line in the app's data view (node_exporter's own name for it)
    '# TYPE node_uname_info gauge', `node_uname_info{nodename="${esc(os.hostname())}"} 1`);
  for (const [path, fn] of blocks) {
    try { out.push(...fn(fs.readFileSync(path, 'utf8'))); } catch { /* skip block, keep serving the rest */ }
  }
  hot = Math.max(hot, ...hw.filter((x) => kindOf(x.sensor) === 'temp' && TEMP_KEEP(x)).map((x) => x.value));
  out.push(...tempLines(hw, full), ...fanLines(hw), ...otherLines(hw, full));
  if (process.env.FAKE_FANS) { // manual testing of the FAN card: rpm follows the hottest kept temp, +-3% jitter, plus random 1-5 s spikes to 100-2300 rpm per fan
    const rpm = (k, i) => spike(i) ?? Math.round((600 + 25 * (hot - 30)) * k * (1 + (Math.random() - 0.5) * 0.06));
    out.push(`node_hwmon_fan_rpm{chip="nct6775",sensor="fan1"} ${rpm(1, 0)}`, `node_hwmon_fan_rpm{chip="nct6775",sensor="fan2"} ${rpm(0.6, 1)}`);
    shown.push({ chip: 'nct6775', sensor: 'fan1', label: 'CPU Fan' }, { chip: 'nct6775', sensor: 'fan2', label: 'Case Fan' });
  }
  out.push(...chipNameLines(shown), ...labelLines(shown));
  try { out.push(...diskInfoLines(fs.readFileSync('/proc/diskstats', 'utf8'))); } catch { /* same skip rule */ }
  return out;
}

const HELP = {
  node_scrape_collector_success: '1 if the last sensor snapshot succeeded',
  node_fancontrol_engine_found: '1 if the engine behind the sensors was found',
  node_fancontrol_hardware_sensors_available: '1 if the hardware sensor list was reachable',
  node_fancontrol_lock_wait_seconds: 'Longest wait for the engine lock in the last minute',
  freenode_schema_version: 'Version of the metrics contract',
  freenode_build_info: 'Server version and schema version',
  node_uname_info: 'Name of this machine',
  node_cpu_seconds_total: 'Seconds the CPUs spent in each mode, summed over all logical CPUs',
  node_cpu_count: 'Number of logical CPUs',
  node_cpu_load_ratio: 'Total CPU load, 0 to 1',
  node_cpu_core_max_load_ratio: 'Load of the busiest core, 0 to 1',
  node_disk_read_bytes_total: 'Bytes read from the disk',
  node_disk_written_bytes_total: 'Bytes written to the disk',
  node_disk_read_bytes_per_second: 'Read rate of the disk',
  node_disk_write_bytes_per_second: 'Write rate of the disk',
  node_disk_free_bytes: 'Free space of the mounted filesystems of the disk',
  node_disk_total_bytes: 'Size of the mounted filesystems of the disk',
  node_disk_info: 'Drive model',
  node_network_receive_bytes_total: 'Bytes received',
  node_network_transmit_bytes_total: 'Bytes transmitted',
  node_hwmon_temp_celsius: 'Temperature in degrees Celsius',
  node_hwmon_fan_rpm: 'Fan speed in revolutions per minute',
  node_hwmon_pwm: 'Fan control output, 0 to 255',
  node_hwmon_in_volts: 'Voltage in volts',
  node_hwmon_power_watt: 'Power in watts',
  node_hwmon_freq_hertz: 'Clock in hertz',
  node_hwmon_chip_names: 'Device name of each chip',
  node_hwmon_sensor_label: 'Display name of each sensor',
};
for (const k of MEM_KEYS) HELP[`node_memory_${k}_bytes`] = `${k} from /proc/meminfo, in bytes`;
const withHelp = (ls) => ls.flatMap((l) => { const m = /^# TYPE (\S+)/.exec(l); return m && HELP[m[1]] ? [`# HELP ${m[1]} ${HELP[m[1]]}`, l] : [l]; });

const render = (full = false) => withHelp(lines(full)).join('\n') + '\n';

// CRC-32 (IEEE, as zlib) for the /metrics_layout and /metrics_compact framing
const CRC = Array.from({ length: 256 }, (_, n) => { for (let k = 0; k < 8; k++) n = n & 1 ? 0xedb88320 ^ (n >>> 1) : n >>> 1; return n >>> 0; });
const crc32 = (str) => { let c = 0xffffffff; for (const b of Buffer.from(str)) c = CRC[(c ^ b) & 255] ^ (c >>> 8); return ((c ^ 0xffffffff) >>> 0).toString(16).padStart(8, '0'); };

// Polling-client bodies of METRICS_SCHEMA.md: the filtered samples without HELP/TYPE and join tables; `L<layout id>`, the lines, `C<crc of everything before it>`.
function framed(rows) {
  const keys = rows.map((r) => r.slice(0, r.lastIndexOf(' ')));
  const id = crc32(keys.map((k) => k + '\n').join(''));
  return { id, keys, values: rows.map((r) => r.slice(r.lastIndexOf(' ') + 1)) };
}
// schema 2: layout keys of series with a node_hwmon_sensor_label entry end in that label
function withLabels(ls) {
  const names = new Map();
  for (const l of ls) { const m = /^node_hwmon_sensor_label\{chip="(.*)",sensor="([^"]*)",label="(.*)"\} 1$/.exec(l); if (m) names.set(`${m[1]}\0${m[2]}`, m[3]); }
  return ls.filter((l) => l && !l.startsWith('#') && !JOIN.test(l)).map((l) => {
    const m = /^(node_hwmon_\w+)\{chip="(.*)",sensor="([^"]*)"\} (.*)$/.exec(l);
    const name = m && names.get(`${m[2]}\0${m[3]}`);
    return name == null ? l : `${m[1]}{chip="${m[2]}",sensor="${m[3]}",label="${name}"} ${m[4]}`;
  });
}
function polling(kind) {
  const f = framed(withLabels(lines()));
  const body = `L${f.id}\n` + (kind === 'layout' ? f.keys : f.values).map((l) => l + '\n').join('');
  return body + `C${crc32(body)}\n`;
}

const memo = new Map();
function cached(key, fn) {
  const m = memo.get(key);
  if (CACHE_MS && m && Date.now() - m.t < CACHE_MS) return m.v;
  const v = fn();
  memo.set(key, { t: Date.now(), v });
  return v;
}

module.exports = { loadLines, diskRateLines, diskSpaceLines, labelLines, chipNameLines, diskInfoLines, otherLines, crc32, cpuLines, memLines, diskLines, netLines, tempLines, fanLines, readHwmon, render, polling, withLabels };

if (require.main === module) {
  const port = Number(process.env.PORT) || 9117;
  http.createServer((req, res) => {
    res.on('finish', () => console.log(`${new Date().toISOString()} ${req.socket.remoteAddress} ${req.method} ${req.url} ${res.statusCode}`));
    const path = req.url.split('?')[0];
    const body = req.method !== 'GET' ? null : path === '/metrics' ? cached(path, render) : path === '/metrics_full' ? cached(path, () => render(true))
      : path === '/metrics_layout' ? cached(path, () => polling('layout')) : path === '/metrics_compact' ? cached(path, () => polling('compact')) : null;
    if (body !== null) {
      res.writeHead(200, { 'Content-Type': 'text/plain; version=0.0.4' });
      res.end(body);
    } else {
      res.writeHead(404).end();
    }
  }).on('connection', (s) => { // a silent drop (no FIN) shows up only when the 5 s keep-alive idle timeout closes the socket
    const who = `${s.remoteAddress}:${s.remotePort}`;
    console.log(`${new Date().toISOString()} connected ${who}`);
    s.on('close', () => console.log(`${new Date().toISOString()} disconnected ${who}`));
  }).listen(port, '0.0.0.0', () => {
    console.log(`listening on 0.0.0.0:${port} (all IPv4 interfaces), reachable at:`);
    for (const [name, addrs] of Object.entries(os.networkInterfaces()))
      for (const a of addrs) if (a.family === 'IPv4') console.log(`  ${name} ${a.address}:${port}`);
    console.log('first /metrics:\n' + render());
  });
}
