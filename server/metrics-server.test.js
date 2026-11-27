const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { loadLines, diskRateLines, diskSpaceLines, chipNameLines, diskInfoLines, otherLines, crc32, polling, cpuLines, labelLines, memLines, diskLines, netLines, tempLines, fanLines, readHwmon, render, withLabels } = require('./metrics-server');

test('cpuLines uses aggregate line only, jiffies/100', () => {
  const out = cpuLines('cpu  100 10 50 1000 5 2 3 0 0 0\ncpu0 999 999 999 999 999 999 999 999 0 0\n');
  assert.ok(out.includes('# TYPE node_cpu_seconds_total counter'));
  assert.ok(out.includes('node_cpu_seconds_total{cpu="total",mode="user"} 1'));
  assert.ok(out.includes('node_cpu_seconds_total{cpu="total",mode="idle"} 10'));
  assert.ok(out.includes('node_cpu_seconds_total{cpu="total",mode="iowait"} 0.05'));
  assert.strictEqual(out.filter((l) => l.startsWith('node_cpu_seconds')).length, 8);
  assert.ok(out.some((l) => /^node_cpu_count \d+$/.test(l)));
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
  assert.ok(out.includes('node_hwmon_temp_celsius{chip="coretemp",sensor="temp1"} 45'));
  assert.ok(out.includes('node_hwmon_temp_celsius{chip="nvme",sensor="temp1"} 35.85'));
  assert.ok(out.includes('node_hwmon_temp_celsius{chip="amdgpu",sensor="temp1"} 55'));
  assert.ok(!out.some((l) => l.includes('Core 0') || l.includes('Sensor 1') || l.includes('iwlwifi')));
});

test('fanLines emits every fan, TYPE only when none', () => {
  const out = fanLines([{ chip: 'nct6775', sensor: 'fan1', label: 'CPU Fan', value: 1450 }]);
  assert.ok(out.includes('node_hwmon_fan_rpm{chip="nct6775",sensor="fan1"} 1450'));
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
  const out = labelLines([{ chip: 'c', sensor: 'fan1', label: 'a"b\\c}\nd', value: 1 }]).join('\n');
  assert.ok(out.includes('label="a\\"b\\\\c) d"'));
});

test('render names the host', () => {
  assert.match(render(), /^node_uname_info\{nodename="[^"\n}]*"\} 1$/m);
});

test('full render adds every temperature, labelLines joins names, schema version is served', () => {
  const e = [{ chip: 'x', sensor: 'temp1', label: 'Odd', value: 40 }, { chip: 'x', sensor: 'fan1', label: '', value: 9 }];
  assert.ok(!tempLines(e).some((l) => l.includes('chip="x"')));
  assert.ok(tempLines(e, true).some((l) => l.includes('chip="x"')));
  assert.deepStrictEqual(labelLines(e).slice(1), ['node_hwmon_sensor_label{chip="x",sensor="temp1",label="Odd"} 1']);
  assert.ok(render().includes('\nfreenode_schema_version 2\n'));
});

test('samples carry only chip and sensor, names are in the join tables', () => {
  const e = [{ chip: 'nct6775', sensor: 'fan1', label: 'CPU Fan', value: 1 }, { chip: 'nct6775', sensor: 'fan2', label: '', value: 2 }];
  assert.ok(!fanLines(e).join('').includes('label='));
  assert.deepStrictEqual(chipNameLines(e), ['# TYPE node_hwmon_chip_names gauge', 'node_hwmon_chip_names{chip="nct6775",chip_name="nct6775"} 1']);
});

test('otherLines: pwm always, volts, watts and hertz only when full', () => {
  const e = [{ chip: 'c', sensor: 'pwm1', value: 128 }, { chip: 'c', sensor: 'in0', value: 1.2 }, { chip: 'c', sensor: 'power1', value: 30 }, { chip: 'c', sensor: 'freq1', value: 5e6 }];
  assert.deepStrictEqual(otherLines(e), ['# TYPE node_hwmon_pwm gauge', 'node_hwmon_pwm{chip="c",sensor="pwm1"} 128']);
  const full = otherLines(e, true).join('\n');
  assert.ok(full.includes('node_hwmon_in_volts{chip="c",sensor="in0"} 1.2') && full.includes('node_hwmon_power_watt{') && full.includes('node_hwmon_freq_hertz{'));
});

test('readHwmon converts in, power and pwm', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'hwmon-'));
  try {
    fs.mkdirSync(path.join(root, 'hwmon0'));
    for (const [f, v] of [['name', 'x'], ['in0_input', '1200'], ['power1_input', '30000000'], ['pwm1', '128'], ['freq1_input', '5000']]) fs.writeFileSync(path.join(root, 'hwmon0', f), v + '\n');
    const by = Object.fromEntries(readHwmon(root).map((e) => [e.sensor, e.value]));
    assert.deepStrictEqual(by, { in0: 1.2, power1: 30, pwm1: 128, freq1: 5000 });
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test('diskInfoLines names drives that have a model', () => {
  const t = ' 259 0 nvme0n1 1 0 1 0 1 0 1 0 0 0 0\n   8 0 sda 1 0 1 0 1 0 1 0 0 0 0';
  assert.deepStrictEqual(diskInfoLines(t, (d) => (d === 'sda' ? 'ST "1"' : '')), ['# TYPE node_disk_info gauge', 'node_disk_info{device="sda",model="ST \\"1\\""} 1']);
});

test('crc32 is zlib\'s', () => {
  assert.strictEqual(crc32('123456789'), 'cbf43926');
  assert.strictEqual(crc32(''), '00000000');
});

test('polling bodies are framed and line up with each other', () => {
  const frame = (b) => { const ls = b.trimEnd().split('\n'); const c = ls.pop(); return { id: ls[0], rows: ls.slice(1), crcOk: c === 'C' + crc32(b.slice(0, b.lastIndexOf('C'))) }; };
  const l = frame(polling('layout')), c = frame(polling('compact'));
  assert.ok(l.crcOk && c.crcOk);
  assert.match(l.id, /^L[0-9a-f]{8}$/);
  assert.strictEqual(l.id, c.id);
  assert.strictEqual(l.rows.length, c.rows.length);
  assert.ok(l.rows.includes('node_cpu_count') && l.rows.some((r) => r.startsWith('node_cpu_seconds_total{cpu="total",mode="user"}')));
  assert.ok(!l.rows.some((r) => r.startsWith('#') || r.startsWith('node_hwmon_sensor_label') || r.startsWith('node_disk_info')));
});

test('withLabels puts the sensor_label name last in layout keys, only where the join table has one', () => {
  const ls = ['# TYPE x gauge', 'node_hwmon_fan_rpm{chip="a",sensor="fan1"} 5', 'node_hwmon_fan_rpm{chip="a",sensor="fan2"} 6', 'node_cpu_count 4',
    'node_hwmon_sensor_label{chip="a",sensor="fan1",label="Fan #1"} 1', 'node_hwmon_chip_names{chip="a",chip_name="a"} 1'];
  assert.deepStrictEqual(withLabels(ls), ['node_hwmon_fan_rpm{chip="a",sensor="fan1",label="Fan #1"} 5', 'node_hwmon_fan_rpm{chip="a",sensor="fan2"} 6', 'node_cpu_count 4']);
});

test('render serves the status and version series of the schema', () => {
  const t = render();
  for (const n of ['node_scrape_collector_success{collector="fancontrol"} ', 'node_fancontrol_engine_found 1', 'node_fancontrol_hardware_sensors_available ', 'node_fancontrol_lock_wait_seconds ', 'freenode_build_info{version="'])
    assert.ok(t.includes('\n' + n), n);
});

test('loadLines: since boot first, then the window; busiest core', () => {
  const stat = (a, b) => `cpu  ${a} 0 0 ${b} 0 0 0 0\ncpu0 ${a} 0 0 ${b} 0 0 0 0\ncpu1 0 0 0 ${a + b} 0 0 0 0\n`;
  const first = loadLines(stat(10, 90), 1000);
  const v = (ls, n) => Number(ls.find((l) => l.startsWith(n + '{')).split(' ')[1]);
  assert.ok(Math.abs(v(first, 'node_cpu_load_ratio') - 0.1) < 1e-9);
  assert.ok(Math.abs(v(first, 'node_cpu_core_max_load_ratio') - 0.1) < 1e-9);
  const soon = loadLines(stat(110, 90), 1500); // under 1 s: still the window from the first reading
  assert.ok(soon.some((l) => l.startsWith('node_cpu_load_ratio') && Number(l.split(' ')[1]) > 0.5));
});

test('diskRateLines needs a window, diskSpaceLines sums partitions', () => {
  const d = (r) => ` 259 0 nvme9n1 1 0 ${r} 0 1 0 ${r} 0 0 0 0`;
  assert.ok(diskRateLines(d(0), 1000).includes('node_disk_read_bytes_per_second{device="nvme9n1"} 0'));
  assert.ok(diskRateLines(d(2000), 3000).includes('node_disk_read_bytes_per_second{device="nvme9n1"} 512000'));
  const out = diskSpaceLines('/dev/sda1 /a ext4 rw 0 0\n/dev/sda2 /b ext4 rw 0 0\n/dev/sda1 /a2 ext4 rw 0 0\ntmpfs /t tmpfs rw 0 0\n', () => ({ bavail: 1, blocks: 4, bsize: 1024 }));
  assert.deepStrictEqual(out.filter((l) => !l.startsWith('#')), ['node_disk_free_bytes{device="sda"} 2048', 'node_disk_total_bytes{device="sda"} 8192']);
});

test('render has HELP before TYPE', () => {
  assert.match(render(), /# HELP node_cpu_seconds_total [^\n]+\n# TYPE node_cpu_seconds_total counter/);
});
