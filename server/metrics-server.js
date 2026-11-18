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

function netLines(text) {
  const rx = [], tx = [];
  for (const l of text.split('\n')) {
    const i = l.indexOf(':');
    if (i < 0) continue;
    const dev = l.slice(0, i).trim();
    if (dev === 'lo') continue;
    const f = l.slice(i + 1).trim().split(/\s+/);
    rx.push(`node_network_receive_bytes_total{device="${dev}"} ${f[0]}`);
    tx.push(`node_network_transmit_bytes_total{device="${dev}"} ${f[8]}`);
  }
  return ['# TYPE node_network_receive_bytes_total counter', ...rx, '# TYPE node_network_transmit_bytes_total counter', ...tx];
}

function render() {
  const blocks = [['/proc/stat', cpuLines], ['/proc/meminfo', memLines], ['/proc/diskstats', diskLines], ['/proc/net/dev', netLines]];
  const out = [];
  for (const [path, fn] of blocks) {
    try { out.push(...fn(fs.readFileSync(path, 'utf8'))); } catch { /* skip block, keep serving the rest */ }
  }
  return out.join('\n') + '\n';
}

module.exports = { cpuLines, memLines, diskLines, netLines, render };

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
  }).listen(port, '0.0.0.0', () => {
    console.log(`listening on 0.0.0.0:${port} (all IPv4 interfaces), reachable at:`);
    for (const [name, addrs] of Object.entries(os.networkInterfaces()))
      for (const a of addrs) if (a.family === 'IPv4') console.log(`  ${name} ${a.address}:${port}`);
    console.log('first /metrics:\n' + render());
  });
}
