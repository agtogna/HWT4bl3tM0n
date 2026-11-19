// Exports this PC's /proc stats as Prometheus text for the tablet dashboard.
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');

const CPU_MODES = ['user', 'nice', 'system', 'idle', 'iowait', 'irq', 'softirq', 'steal'];
const MEM_KEYS = ['MemTotal', 'MemFree', 'MemAvailable', 'Buffers', 'Cached', 'Slab', 'KernelStack', 'PageTables'];
const DISK_RE = /^(sd[a-z]+|vd[a-z]+|nvme\d+n\d+)$/;

// shortcut: assumes USER_HZ=100, true on Linux x86/arm; read sysconf(CLK_TCK) if it ever differs.
function cpuLines(text) {
  const f = text.split('\n').find((l) => l.startsWith('cpu ')).trim().split(/\s+/).slice(1);
  return [
    '# TYPE node_cpu_seconds_total counter',
    ...CPU_MODES.map((m, i) => `node_cpu_seconds_total{mode="${m}"} ${Number(f[i]) / 100}`),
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
const hwmonLabels = (e) => `chip="${esc(e.chip)}",sensor="${e.sensor}",label="${esc(e.label)}"`;

function tempLines(entries) {
  return ['# TYPE node_hwmon_temp_celsius gauge',
    ...entries.filter((e) => e.sensor.startsWith('temp') && TEMP_KEEP(e)).map((e) => `node_hwmon_temp_celsius{${hwmonLabels(e)}} ${e.value}`)];
}

function fanLines(entries) {
  return ['# TYPE node_hwmon_fan_rpm gauge',
    ...entries.filter((e) => e.sensor.startsWith('fan')).map((e) => `node_hwmon_fan_rpm{${hwmonLabels(e)}} ${e.value}`)];
}

// Unreadable files are skipped, not thrown: a sensor vanishing must not crash the server.
function readHwmon(root = '/sys/class/hwmon') {
  const read = (p) => { try { return fs.readFileSync(p, 'utf8').trim(); } catch { return null; } };
  const out = [];
  for (const dir of fs.readdirSync(root)) {
    try {
      const chip = read(`${root}/${dir}/name`);
      if (chip === null) continue;
      for (const f of fs.readdirSync(`${root}/${dir}`)) {
        const m = /^((temp|fan)\d+)_input$/.exec(f);
        const raw = m && read(`${root}/${dir}/${f}`);
        if (raw === null || raw === '') continue;
        const value = Number(raw) / (m[2] === 'temp' ? 1000 : 1);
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

function render() {
  const blocks = [['/proc/stat', cpuLines], ['/proc/meminfo', memLines], ['/proc/diskstats', diskLines], ['/proc/net/dev', netLines]];
  // which machine this is, shown as a raw line in the app's data view (node_exporter's own name for it)
  const out = ['# TYPE node_uname_info gauge', `node_uname_info{nodename="${esc(os.hostname())}"} 1`];
  for (const [path, fn] of blocks) {
    try { out.push(...fn(fs.readFileSync(path, 'utf8'))); } catch { /* skip block, keep serving the rest */ }
  }
  let hot = 30;
  try { const e = hwmon(); out.push(...tempLines(e), ...fanLines(e)); hot = Math.max(hot, ...e.filter((x) => x.sensor.startsWith('temp') && TEMP_KEEP(x)).map((x) => x.value)); } catch { /* same skip rule */ }
  if (process.env.FAKE_FANS) { // manual testing of the FAN card: rpm follows the hottest kept temp, +-3% jitter, plus random 1-5 s spikes to 100-2300 rpm per fan
    const rpm = (k, i) => spike(i) ?? Math.round((600 + 25 * (hot - 30)) * k * (1 + (Math.random() - 0.5) * 0.06));
    out.push(`node_hwmon_fan_rpm{chip="nct6775",sensor="fan1",label="CPU Fan"} ${rpm(1, 0)}`, `node_hwmon_fan_rpm{chip="nct6775",sensor="fan2",label="Case Fan"} ${rpm(0.6, 1)}`);
  }
  return out.join('\n') + '\n';
}

module.exports = { cpuLines, memLines, diskLines, netLines, tempLines, fanLines, readHwmon, render };

if (require.main === module) {
  const port = Number(process.env.PORT) || 9100;
  http.createServer((req, res) => {
    res.on('finish', () => console.log(`${new Date().toISOString()} ${req.socket.remoteAddress} ${req.method} ${req.url} ${res.statusCode}`));
    if (req.method === 'GET' && req.url.split('?')[0] === '/metrics') {
      res.writeHead(200, { 'Content-Type': 'text/plain; version=0.0.4' });
      res.end(render());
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
