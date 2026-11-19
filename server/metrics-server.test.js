const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { cpuLines, memLines, diskLines, netLines, tempLines, fanLines, readHwmon, render } = require('./metrics-server');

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
    '   wg0: 99 1 0 0 0 0 0 0 99 1 0 0 0 0 0 0',
  ].join('\n');
  const out = netLines(t, (dev) => dev !== 'wg0').join('\n');
  assert.ok(!out.includes('device="lo"'));
  assert.ok(!out.includes('device="wg0"'), 'a virtual device would count its bytes twice');
  assert.ok(out.includes('node_network_receive_bytes_total{device="eth0"} 123'));
  assert.ok(out.includes('node_network_transmit_bytes_total{device="eth0"} 456'));
});

test('tempLines keeps only known chips', () => {
  const out = tempLines([
    { chip: 'coretemp', sensor: 'temp1', label: 'Package id 0', value: 45 },
    { chip: 'coretemp', sensor: 'temp2', label: 'Core 0', value: 40 },
    { chip: 'acpitz', sensor: 'temp1', label: '', value: 30 },
    { chip: 'nvme', sensor: 'temp1', label: 'Composite', value: 35.85 },
    { chip: 'nvme', sensor: 'temp2', label: 'Sensor 1', value: 50 },
    { chip: 'iwlwifi_1', sensor: 'temp1', label: '', value: 41 },
    { chip: 'amdgpu', sensor: 'temp1', label: 'edge', value: 55 },
  ]);
  assert.ok(out.includes('# TYPE node_hwmon_temp_celsius gauge'));
  assert.ok(out.includes('node_hwmon_temp_celsius{chip="coretemp",sensor="temp1",label="Package id 0"} 45'));
  assert.ok(out.includes('node_hwmon_temp_celsius{chip="nvme",sensor="temp1",label="Composite"} 35.85'));
  assert.ok(out.includes('node_hwmon_temp_celsius{chip="amdgpu",sensor="temp1",label="edge"} 55'));
  assert.ok(!out.some((l) => l.includes('Core 0') || l.includes('Sensor 1') || l.includes('iwlwifi')));
});

test('fanLines emits every fan, TYPE only when none', () => {
  const out = fanLines([{ chip: 'nct6775', sensor: 'fan1', label: 'CPU Fan', value: 1450 }]);
  assert.ok(out.includes('node_hwmon_fan_rpm{chip="nct6775",sensor="fan1",label="CPU Fan"} 1450'));
  assert.deepStrictEqual(fanLines([]), ['# TYPE node_hwmon_fan_rpm gauge']);
});

test('readHwmon reads temps in C and skips unreadable chips', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'hwmon-'));
  try {
    fs.mkdirSync(path.join(root, 'hwmon0'));
    fs.writeFileSync(path.join(root, 'hwmon0', 'name'), 'coretemp\n');
    fs.writeFileSync(path.join(root, 'hwmon0', 'temp1_input'), '45500\n');
    fs.writeFileSync(path.join(root, 'hwmon0', 'temp1_label'), 'Package id 0\n');
    fs.mkdirSync(path.join(root, 'hwmon1')); // no name file: skipped
    const out = readHwmon(root);
    assert.deepStrictEqual(out, [{ chip: 'coretemp', sensor: 'temp1', label: 'Package id 0', value: 45.5 }]);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test('label values cannot break the exposition line', () => {
  const out = fanLines([{ chip: 'c', sensor: 'fan1', label: 'a"b\\c}\nd', value: 1 }]).join('\n');
  assert.ok(out.includes('label="a\\"b\\\\c) d"'));
});

test('render names the host', () => {
  assert.match(render(), /^node_uname_info\{nodename="[^"\n}]*"\} 1$/m);
});
