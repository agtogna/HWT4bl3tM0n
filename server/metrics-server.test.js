const test = require('node:test');
const assert = require('node:assert');
const { cpuLines, memLines, diskLines, netLines } = require('./metrics-server');

test('cpuLines uses aggregate line only, jiffies/100', () => {
  const out = cpuLines('cpu  100 10 50 1000 5 2 3 0 0 0\ncpu0 999 999 999 999 999 999 999 999 0 0\n');
  assert.ok(out.includes('# TYPE node_cpu_seconds_total counter'));
  assert.ok(out.includes('node_cpu_seconds_total{mode="user"} 1'));
  assert.ok(out.includes('node_cpu_seconds_total{mode="idle"} 10'));
  assert.ok(out.includes('node_cpu_seconds_total{mode="iowait"} 0.05'));
  assert.strictEqual(out.filter((l) => l.startsWith('node_cpu')).length, 8);
});

test('memLines converts kB to bytes', () => {
  const out = memLines('MemTotal:        2048 kB\nMemFree:         1024 kB\nHugePages_Total: 0\n');
  assert.ok(out.includes('node_memory_MemTotal_bytes 2097152'));
  assert.ok(out.includes('node_memory_MemFree_bytes 1048576'));
  assert.ok(out.includes('# TYPE node_memory_MemTotal_bytes gauge'));
  assert.ok(!out.some((l) => l.includes('HugePages')));
});

test('diskLines keeps whole disks only', () => {
  const t = [
    ' 259 0 nvme0n1 10 0 100 0 20 0 200 0 0 0 0',
    ' 259 1 nvme0n1p1 1 0 1 0 1 0 1 0 0 0 0',
    '   7 0 loop0 1 0 1 0 1 0 1 0 0 0 0',
    '   8 0 sda 5 0 8 0 6 0 16 0 0 0 0',
  ].join('\n');
  const out = diskLines(t).join('\n');
  assert.ok(out.includes('node_disk_read_bytes_total{device="nvme0n1"} 51200'));
  assert.ok(out.includes('node_disk_written_bytes_total{device="nvme0n1"} 102400'));
  assert.ok(out.includes('device="sda"'));
  assert.ok(!out.includes('nvme0n1p1') && !out.includes('loop0'));
});

test('netLines skips lo, handles glued colon', () => {
  const t = [
    'Inter-|   Receive                 |  Transmit',
    ' face |bytes packets errs drop fifo frame compressed multicast|bytes packets',
    '    lo: 500 1 0 0 0 0 0 0 500 1 0 0 0 0 0 0',
    '  eth0:123 1 0 0 0 0 0 0 456 1 0 0 0 0 0 0',
  ].join('\n');
  const out = netLines(t).join('\n');
  assert.ok(!out.includes('device="lo"'));
  assert.ok(out.includes('node_network_receive_bytes_total{device="eth0"} 123'));
  assert.ok(out.includes('node_network_transmit_bytes_total{device="eth0"} 456'));
});
