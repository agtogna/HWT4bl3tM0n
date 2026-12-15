package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

class PrometheusTest {
    private val sample = """
        # HELP node_cpu_seconds_total cpu
        # TYPE node_cpu_seconds_total counter
        node_cpu_seconds_total{mode="user"} 1
        node_cpu_seconds_total{mode="nice"} 0.5
        node_cpu_seconds_total{mode="system"} 2
        node_cpu_seconds_total{mode="idle"} 10
        node_cpu_seconds_total{mode="iowait"} 3
        node_cpu_seconds_total{mode="irq"} 0.25
        node_cpu_seconds_total{mode="softirq"} 0.25
        node_cpu_seconds_total{mode="steal"} 0

        node_memory_MemTotal_bytes 2097152
        node_memory_MemFree_bytes 1048576
        node_disk_read_bytes_total{device="sda"} 1024
        node_disk_read_bytes_total{device="sdb"} 512
        node_disk_written_bytes_total{device="sda"} 2048
        node_disk_written_bytes_total{device="sdb"} 1024
        node_network_receive_bytes_total{device="eth0"} 100
        node_network_receive_bytes_total{device="wlan0"} 50
        node_network_transmit_bytes_total{device="eth0"} 7
        node_network_transmit_bytes_total{device="wlan0"} 3
        node_hwmon_temp_celsius{chip="coretemp",sensor="temp1",label="Package id 0"} 45
        node_hwmon_temp_celsius{chip="nvme",sensor="temp1",label="Composite"} 35.5
        node_hwmon_fan_rpm{chip="nct6775",sensor="fan1",label="CPU Fan"} 1450
        node_hwmon_fan_rpm{chip="nct6775",sensor="fan2",label=""} 900
    """.trimIndent()

    @Test fun parsesAll() {
        val p = parseProm(sample)
        val c = p.cpu!!
        assertEquals(150L, c.user)
        assertEquals(250L, c.sys)
        assertEquals(300L, c.iowait)
        assertEquals(1700L, c.total)
        assertEquals(2048L, p.memKb["MemTotal"])
        assertEquals(1024L, p.memKb["MemFree"])
        assertArrayEquals(longArrayOf(3, 6), p.disk)
        assertArrayEquals(longArrayOf(150, 10), p.net)
        assertEquals(45f, p.temps["coretemp"])
        assertEquals(35.5f, p.temps["nvme"])
        assertEquals(1450f, p.fans["CPU Fan"])
        assertEquals(900f, p.fans["nct6775 fan2"])
    }

    @Test fun duplicateHwmonKeyKeepsMax() {
        val p = parseProm(
            "node_hwmon_temp_celsius{chip=\"nvme\",sensor=\"temp1\",label=\"Composite\"} 30\n" +
            "node_hwmon_temp_celsius{chip=\"nvme\",sensor=\"temp1\",label=\"Sensor 2\"} 41.5\n" +
            "node_hwmon_fan_rpm{chip=\"f\",sensor=\"fan3\",label=\"\"} 700\n")
        assertEquals(41.5f, p.temps["nvme"])
        assertEquals(700f, p.fans["f fan3"])
    }

    @Test fun missingGroupsAreNull() {
        val p = parseProm("node_memory_MemTotal_bytes 1024")
        assertNull(p.cpu); assertNull(p.disk); assertNull(p.net)
        assertEquals(1L, p.memKb["MemTotal"])
    }

    @Test fun garbageDoesNotThrow() {
        for (t in listOf("", "\n\n", "{{{ ??? \u0000", "node_cpu_seconds_total{mode=\"user\"} abc", "# only comment")) {
            val p = parseProm(t)
            assertNull(p.cpu); assertNull(p.disk); assertNull(p.net); assertTrue(p.memKb.isEmpty())
            assertTrue(p.temps.isEmpty() && p.fans.isEmpty())
        }
    }

    @Test fun counterResetClampsToZero() {
        assertEquals(0f, diskIo(longArrayOf(100, 100), longArrayOf(50, 50), 1f).value)
    }

    @Test fun memUsesAvailableAndGuardsZeroTotal() {
        val kb = mapOf("MemTotal" to 1000L, "MemAvailable" to 250L, "MemFree" to 100L, "Buffers" to 50L, "Cached" to 150L)
        assertEquals(75f, promMem(kb).value!!, 0.001f)
        assertNull(promMem(kb + ("MemTotal" to 0L)).value)
        assertNull(promMem(emptyMap()).value)
    }
}

class ScanTargetsTest {
    @org.junit.Test fun skipsOwnAddressAndCoversTheSubnet() {
        val t = scanTargets(listOf("192.168.1.10"))
        org.junit.Assert.assertEquals(253, t.size)
        org.junit.Assert.assertFalse("192.168.1.10" in t)
        org.junit.Assert.assertTrue("192.168.1.1" in t && "192.168.1.254" in t)
    }
    @org.junit.Test fun twoInterfacesOnOneSubnetAreNotScannedTwice() {
        val t = scanTargets(listOf("10.0.0.5", "10.0.0.6"))
        org.junit.Assert.assertEquals(t.distinct(), t)
        org.junit.Assert.assertEquals(254, t.size)
    }
    @org.junit.Test fun backoffDoublesUpToThirtySeconds() {
        org.junit.Assert.assertEquals(
            listOf(1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L, 30000L),
            listOf(0, 1, 2, 3, 4, 5, 6, 50).map(::backoffMs),
        )
    }
}

class HostileInputTest {
    private val ones = "node_memory_MemTotal_bytes 2048\nnode_memory_MemFree_bytes 1024\nnode_memory_MemAvailable_bytes 1024\n"

    @org.junit.Test fun negativeNanInfAndAbsurdValuesAreDropped() {
        val p = parseProm(
            "node_cpu_seconds_total{mode=\"user\"} -5\nnode_cpu_seconds_total{mode=\"idle\"} NaN\n" +
            "node_disk_read_bytes_total{device=\"sda\"} Infinity\nnode_network_receive_bytes_total{device=\"e\"} 1e300\n" + ones)
        org.junit.Assert.assertNull(p.cpu); org.junit.Assert.assertNull(p.disk); org.junit.Assert.assertNull(p.net)
        org.junit.Assert.assertEquals(2L, p.memKb["MemTotal"])
    }
    @org.junit.Test fun hwmonHostileValuesAreDropped() {
        val p = parseProm(
            "node_hwmon_temp_celsius{chip=\"c\",sensor=\"t1\",label=\"a\"} -300\n" +
            "node_hwmon_temp_celsius{chip=\"c\",sensor=\"t2\",label=\"b\"} 1e9\n" +
            "node_hwmon_temp_celsius{chip=\"c\",sensor=\"t3\",label=\"c\"} NaN\n" +
            "node_hwmon_fan_rpm{chip=\"f\",sensor=\"fan1\",label=\"d\"} -1\n" +
            "node_hwmon_fan_rpm{chip=\"f\",sensor=\"fan2\",label=\"e\"} 1e9\n")
        org.junit.Assert.assertTrue(p.temps.isEmpty()); org.junit.Assert.assertTrue(p.fans.isEmpty())
    }
    @org.junit.Test fun cpuSecondsAboveCeilingAreDroppedSoTheSumCannotWrap() {
        val modes = listOf("user", "nice", "system", "idle", "iowait", "irq", "softirq", "steal")
        org.junit.Assert.assertNull(parseProm(modes.joinToString("\n") { "node_cpu_seconds_total{mode=\"$it\"} 2e16" }).cpu)
    }
    @org.junit.Test fun byteCountersAboveOnePetabyteStillParse() {
        val p = parseProm("node_network_receive_bytes_total{device=\"e\"} 2e15\nnode_disk_read_bytes_total{device=\"s\"} 4e15\n")
        org.junit.Assert.assertEquals(2_000_000_000_000_000L, p.net!![0])
        org.junit.Assert.assertEquals((4e15 / 512).toLong(), p.disk!![0])
    }
    @org.junit.Test fun availableAboveTotalStaysWithinRange() {
        val v = promMem(mapOf("MemTotal" to 100L, "MemAvailable" to 500L, "MemFree" to 10L)).value!!
        org.junit.Assert.assertEquals(0f, v, 0f)
    }
    @org.junit.Test fun readCappedAcceptsNormalAndRejectsOversize() {
        org.junit.Assert.assertEquals("abc", readCapped(java.io.StringReader("abc"), 10))
        org.junit.Assert.assertNull(readCapped(java.io.StringReader("x".repeat(100)), 10))
    }
    @org.junit.Test fun tempsHottestWinsAndGpuIsOptional() {
        val t = mapOf("coretemp" to 45f, "acpitz" to 30f, "nvme" to 35f)
        val m = promTemps(t)
        org.junit.Assert.assertEquals(45f, m.value!!, 0f); org.junit.Assert.assertEquals(100f, m.max!!, 0f)
        org.junit.Assert.assertEquals(" C", m.unit)
        org.junit.Assert.assertEquals(listOf("CPU", "Chip", "Disk"), m.segments.filter { it.legend }.map { it.name })
        val g = promTemps(t + ("amdgpu" to 70f))
        org.junit.Assert.assertEquals(70f, g.value!!, 0f)
        org.junit.Assert.assertEquals(listOf("CPU", "Chip", "GPU", "Disk"), g.segments.filter { it.legend }.map { it.name })
    }
    @org.junit.Test fun diskUsesTheHostsPerSecondSeriesSummedOverDrives() {
        val p = parseProm("node_disk_read_bytes_per_second{device=\"a\"} 1000000\nnode_disk_read_bytes_per_second{device=\"b\"} 500000\nnode_disk_write_bytes_per_second{device=\"a\"} 250000\n")
        val m = diskRate(p.diskRate!!)
        org.junit.Assert.assertEquals(1.75f, m.value!!, 1e-6f)
        org.junit.Assert.assertEquals(listOf(1.5f, 0.25f), m.segments.map { it.value })
        org.junit.Assert.assertNull(parseProm("node_disk_read_bytes_total{device=\"a\"} 5\n").diskRate)
    }
    @org.junit.Test fun tempsFromCustomSensorsReplaceTheChipGroups() {
        val p = parseProm("""node_hwmon_temp_celsius{chip="mix",sensor="mix",label="MIX"} 42.75
node_hwmon_temp_celsius{chip="mix",sensor="motherboard",label="Motherboard"} 43
node_hwmon_temp_celsius{chip="nvme_2",sensor="temp12",label="Critical Temperature"} 85
""")
        val m = promTemps(p.temps)
        org.junit.Assert.assertEquals(listOf("MIX", "Motherboard"), m.segments.map { it.name })
        org.junit.Assert.assertEquals(43f, m.value!!, 0f)
        org.junit.Assert.assertEquals(listOf("mix/mix", "mix/motherboard"), rawTempKeys(listOf("node_hwmon_temp_celsius{chip=\"mix\",sensor=\"mix\",label=\"MIX\"} 1", "node_hwmon_temp_celsius{chip=\"mix\",sensor=\"motherboard\",label=\"Motherboard\"} 1")))
    }
    @org.junit.Test fun tempsFollowTheCurvesSources() {
        val text = listOf("node_hwmon_temp_celsius{chip=\"amdcpu_0\",sensor=\"temp3\",label=\"Core\"} 41", "node_hwmon_temp_celsius{chip=\"mix\",sensor=\"hotspots\",label=\"Hotspots\"} 44",
            "node_hwmon_temp_celsius{chip=\"nvme_2\",sensor=\"temp12\",label=\"Critical Temperature\"} 85",
            "node_fancontrol_curve_source{curve=\"Mix\",chip=\"mix\",sensor=\"hotspots\"} 1", "node_fancontrol_curve_source{curve=\"CPU\",chip=\"amdcpu_0\",sensor=\"temp3\"} 1",
            "node_fancontrol_curve_source{curve=\"Gone\",chip=\"nope\",sensor=\"x\"} 1")
        val m = promTemps(parseProm(text.joinToString("\n")).temps)
        org.junit.Assert.assertEquals(listOf("CPU", "Mix", "Hotspots"), m.segments.map { it.name }); org.junit.Assert.assertEquals(listOf(41f, 44f, 44f), m.segments.map { it.value })
        org.junit.Assert.assertEquals(44f, m.value!!, 0f)
        val keys = rawTempKeys(text)
        org.junit.Assert.assertEquals(listOf("amdcpu_0/temp3", "mix/hotspots", "mix/hotspots"), keys)
        org.junit.Assert.assertEquals(m.segments[1].color, rawColor(text[1], emptyList(), keys))
        org.junit.Assert.assertNull(rawColor(text[2], emptyList(), keys)) // a temperature no curve uses feeds no card
    }
    @org.junit.Test fun driveLimitsAreNotTemperatures() {
        val p = parseProm("node_hwmon_temp_celsius{chip=\"nvme_2\",sensor=\"temp1\",label=\"Temperature\"} 37\nnode_hwmon_temp_celsius{chip=\"nvme_2\",sensor=\"temp11\",label=\"Warning Temperature\"} 83\nnode_hwmon_temp_celsius{chip=\"nvme_2\",sensor=\"temp12\",label=\"Critical Temperature\"} 85\n")
        org.junit.Assert.assertEquals(37f, promTemps(p.temps).value!!, 0f)
        org.junit.Assert.assertNull(rawColor("node_hwmon_temp_celsius{chip=\"nvme_2\",sensor=\"temp12\",label=\"Critical Temperature\"} 85", emptyList()))
        org.junit.Assert.assertEquals(CYAN, rawColor("node_hwmon_temp_celsius{chip=\"nvme_2\",sensor=\"temp1\",label=\"Temperature\"} 37", emptyList()))
    }
    @org.junit.Test fun duplicateNamesKeepTheColorIndexesAligned() {
        val text = listOf("node_hwmon_temp_celsius{chip=\"mix\",sensor=\"b\",label=\"MIX\"} 50", "node_hwmon_temp_celsius{chip=\"mix\",sensor=\"a\",label=\"MIX\"} 40", "node_hwmon_temp_celsius{chip=\"mix\",sensor=\"z\",label=\"Zed\"} 45")
        val m = promTemps(parseProm(text.joinToString("\n")).temps)
        val keys = rawTempKeys(text)
        org.junit.Assert.assertEquals(listOf("MIX", "Zed"), m.segments.map { it.name })
        org.junit.Assert.assertEquals(m.segments.size, keys.size)
        org.junit.Assert.assertEquals(m.segments[1].color, rawColor(text[2], emptyList(), keys))
    }
    @org.junit.Test fun onlyDiskAndNetAreMeters() {
        org.junit.Assert.assertTrue(diskRate(doubleArrayOf(1.0, 1.0)).meter); org.junit.Assert.assertTrue(diskIo(null, null, 1f).meter)
        org.junit.Assert.assertTrue(net(longArrayOf(0, 0), longArrayOf(1000, 1000), 1f).meter); org.junit.Assert.assertTrue(net(null, null, 1f).meter)
        org.junit.Assert.assertFalse(promTemps(emptyMap()).meter); org.junit.Assert.assertFalse(promFans(emptyMap()).meter); org.junit.Assert.assertFalse(promMem(emptyMap()).meter)
    }
    @org.junit.Test fun customSensorsKeepUserNamesLikeCritical() {
        val p = parseProm("node_hwmon_temp_celsius{chip=\"mix\",sensor=\"c\",label=\"Critical zone\"} 44\n")
        org.junit.Assert.assertEquals(listOf("Critical zone"), promTemps(p.temps).segments.map { it.name })
        org.junit.Assert.assertEquals(listOf("mix/c"), rawTempKeys(listOf("node_hwmon_temp_celsius{chip=\"mix\",sensor=\"c\",label=\"Critical zone\"} 44")))
    }
    @org.junit.Test fun longCurveNamesWithOnePrefixStayApart() {
        val a = "p".repeat(30) + "a"; val b = "p".repeat(30) + "b"
        val text = "node_hwmon_temp_celsius{chip=\"c\",sensor=\"s\"} 40\nnode_fancontrol_curve_source{curve=\"$a\",chip=\"c\",sensor=\"s\"} 1\nnode_fancontrol_curve_source{curve=\"$b\",chip=\"c\",sensor=\"s\"} 1\n"
        org.junit.Assert.assertEquals(2, promTemps(parseProm(text).temps).segments.size)
    }
    @org.junit.Test fun legendAndCurveNamesAreBounded() {
        val many = promFans((1..40).associate { "fan%02d".format(it) to 1f })
        org.junit.Assert.assertEquals(40, many.segments.size); org.junit.Assert.assertEquals(12, many.segments.count { it.legend })
        val long = "x".repeat(500)
        val p = parseProm("node_hwmon_temp_celsius{chip=\"c\",sensor=\"s\"} 40\nnode_fancontrol_curve_source{curve=\"$long\",chip=\"c\",sensor=\"s\"} 1\n")
        org.junit.Assert.assertEquals(24, promTemps(p.temps).segments.single().name.length)
    }
    @org.junit.Test fun tempsEveryGroupIsAnUnstackedChartLine() {
        val m = promTemps(mapOf("coretemp" to 45f, "nvme" to 35f))
        org.junit.Assert.assertFalse(m.stacked)
        org.junit.Assert.assertEquals(listOf(45f, 35f), m.segments.filter { it.chart }.map { it.value })
    }
    @org.junit.Test fun fansEveryFanIsChartedAndListedAndEmptyIsNull() {
        val m = promFans(mapOf("a" to 100f, "b" to 300f))
        org.junit.Assert.assertEquals(300f, m.value!!, 0f); org.junit.Assert.assertNull(m.max)
        org.junit.Assert.assertEquals(" RPM", m.unit); org.junit.Assert.assertFalse(m.stacked)
        org.junit.Assert.assertEquals(listOf(100f, 300f), m.segments.filter { it.chart }.map { it.value })
        val six = promFans(('a'..'f').associate { "$it" to if (it == 'f') 900f else 10f })
        org.junit.Assert.assertEquals(6, six.segments.count { it.legend }); org.junit.Assert.assertEquals(6, six.segments.count { it.chart })
        org.junit.Assert.assertEquals(900f, six.value!!, 0f)
        org.junit.Assert.assertNull(promFans(emptyMap()).value); org.junit.Assert.assertNull(promTemps(emptyMap()).value)
    }
    @org.junit.Test fun fmtUnits() {
        org.junit.Assert.assertEquals("1450 RPM", fmt(1450f, " RPM")); org.junit.Assert.assertEquals("5%", fmt(5f, "%")); org.junit.Assert.assertEquals("2.5 KB/s", fmt(2.5f, " KB/s"))
    }
    @org.junit.Test fun tempHasNoBarAndBelowMinus100IsDropped() {
        org.junit.Assert.assertFalse(promTemps(mapOf("coretemp" to 45f)).bar); org.junit.Assert.assertFalse(promTemps(emptyMap()).bar)
        org.junit.Assert.assertEquals(setOf("coretemp"), parseProm("node_hwmon_temp_celsius{chip=\"coretemp\"} -5\n").temps.keys)
        org.junit.Assert.assertTrue(parseProm("node_hwmon_temp_celsius{chip=\"coretemp\"} -101\n").temps.isEmpty())
    }
    @org.junit.Test fun fanWithoutLabelsHasNoTrailingSpace() {
        org.junit.Assert.assertEquals(setOf("f"), parseProm("node_hwmon_fan_rpm{chip=\"f\"} 5\n").fans.keys)
    }
}

class RawColorTest {
    private val fans = listOf(
        "node_hwmon_fan_rpm{chip=\"c\",sensor=\"fan2\",label=\"Case Fan\"} 500",
        "node_hwmon_fan_rpm{chip=\"c\",sensor=\"fan1\",label=\"CPU Fan\"} 900",
        "node_hwmon_fan_rpm{chip=\"c\",sensor=\"fan3\",label=\"Bad Fan\"} NaN", // the parser drops it, so it takes no color slot
        "node_hwmon_fan_rpm{chip=\"c\",sensor=\"fan1\",label=\"CPU Fan\"} 901", // same fan twice: one slot
    )

    @Test fun fanKeysAreSortedDistinctAndValid() {
        assertEquals(listOf("CPU Fan", "Case Fan"), rawFanKeys(fans))
    }

    @Test fun colorsFollowTheSegments() {
        val k = rawFanKeys(fans)
        assertEquals(GREEN, rawColor("node_cpu_seconds_total{mode=\"nice\"} 1", k))
        assertEquals(RED, rawColor("node_cpu_seconds_total{mode=\"irq\"} 1", k))
        assertEquals(GREY, rawColor("node_cpu_seconds_total{mode=\"idle\"} 1", k))
        assertEquals(PURPLE, rawColor("node_memory_Cached_bytes 1", k))
        assertNull(rawColor("node_memory_MemTotal_bytes 1", k))
        assertEquals(PINK, rawColor("node_disk_written_bytes_total{device=\"d\"} 1", k))
        assertEquals(MAGENTA, rawColor("node_network_transmit_bytes_total{device=\"d\"} 1", k))
        assertEquals(CYAN, rawColor("node_hwmon_temp_celsius{chip=\"nvme\",sensor=\"t\",label=\"\"} 30", k))
        assertEquals(BLUE, rawColor(fans[1], k)) // first fan by sorted name
        assertEquals(GREEN, rawColor(fans[0], k))
    }

    @Test fun unmappedValuesGetAStableFamilyColor() {
        val a = rawValueColor("node_hwmon_in_volts{chip=\"a\",sensor=\"in0\"} 1.2", emptyList())
        assertNotNull(a)
        assertEquals(a, rawValueColor("node_hwmon_in_volts{chip=\"b\",sensor=\"in1\"} 3.3", emptyList()))
        assertEquals(CYAN, rawValueColor("node_disk_read_bytes_total{device=\"d\"} 1", emptyList())) // mapped lines keep their segment color
        assertNull(rawValueColor("node_hwmon_in_volts{chip=\"a\"} NaN", emptyList()))
    }

    @Test fun rejectedOrUnknownLinesHaveNoColor() {
        assertNull(rawColor("node_hwmon_temp_celsius{chip=\"nvme\"} NaN", emptyList()))
        assertNull(rawColor("something_else 1", emptyList()))
    }

    // real time (about 3 s): the loop's delays run on Dispatchers.IO, so virtual time would not reach them
    @Test fun aDropEmitsOneUnreadableSamplePerIntervalThenRecovers() = runBlocking {
        var calls = 0
        val body = "node_hwmon_temp_celsius{chip=\"coretemp\",sensor=\"temp1\",label=\"Package id 0\"} 45\n"
        val src = FanControlMetricSource("http://pc/metrics", now = { System.nanoTime() / 1_000_000 }, get = { u, _, _ -> if (!u.endsWith("/metrics")) null else if (calls++ == 0) null else body }) // layout, compact and full answer 404: plain /metrics
        val t0 = System.nanoTime()
        val out = src.metrics().take(3).toList()
        val ms = (System.nanoTime() - t0) / 1_000_000
        // poll fails at 1 s, backoff 2 s with one unreadable sample at 2 s, poll answers at 3 s
        assertTrue(out[0].all { it.value == null } && out[1].all { it.value == null })
        assertEquals(45f, out[2].first { it.id == "temp" }.value!!, 0f)
        assertTrue("took $ms ms", ms in 2900..4500)
        assertEquals(2, calls)
        assertTrue(src.raw.value.isNotEmpty())
    }

    @Test fun onlyAHostOnOneOfOurSubnetsIsWorthAProbe() {
        val own = listOf("192.168.1.10", "10.0.0.5")
        assertTrue(onSameNet(own, "http://192.168.1.77:9117/metrics")); assertTrue(onSameNet(own, "http://10.0.0.200:9117/metrics"))
        org.junit.Assert.assertFalse(onSameNet(own, "http://192.168.2.77:9117/metrics")); org.junit.Assert.assertFalse(onSameNet(own, "http://pc.local:9117/metrics")); org.junit.Assert.assertFalse(onSameNet(emptyList(), "http://192.168.1.77:9117/metrics"))
    }

    // real time (about 3 s), like the drop test above
    @Test fun theRememberedHostIsAskedFirstAndAloneWhenItAnswers() = runBlocking {
        val cpu = "node_cpu_seconds_total{cpu=\"total\",mode=\"user\"} 4\n"
        val calls = java.util.Collections.synchronizedList(ArrayList<String>()); val found = ArrayList<String>()
        val src = FanControlMetricSource(now = { System.nanoTime() / 1_000_000 }, remembered = "http://192.168.1.50:9117/metrics", onFound = { found += it }, ownIps = { listOf("192.168.1.10") },
            get = { u, _, _ -> calls += u; if (u == "http://192.168.1.50:9117/metrics") cpu else null })
        src.metrics().take(1).toList()
        assertTrue(calls.all { it.startsWith("http://192.168.1.50:9117") })
        assertTrue(found.isEmpty()) // it was the remembered one already
    }
    @Test fun aRememberedHostOnAnotherNetworkIsSkippedAndTheNewOneIsRemembered() = runBlocking {
        val cpu = "node_cpu_seconds_total{cpu=\"total\",mode=\"user\"} 4\n"
        val calls = java.util.Collections.synchronizedList(ArrayList<String>()); val found = ArrayList<String>()
        val src = FanControlMetricSource(now = { System.nanoTime() / 1_000_000 }, remembered = "http://10.9.9.9:9117/metrics", onFound = { found += it }, ownIps = { listOf("192.168.1.10") },
            get = { u, _, _ -> calls += u; if (u == "http://192.168.1.77:9117/metrics") cpu else null })
        src.metrics().take(2).toList()
        assertTrue(calls.none { it.startsWith("http://10.9.9.9") })
        assertEquals(listOf("http://192.168.1.77:9117/metrics"), found)
    }

    @Test fun fanControlPluginSample() {
        val p = parseProm("""
            node_cpu_seconds_total{cpu="total",mode="user"} 4
            node_cpu_seconds_total{cpu="total",mode="idle"} 12
            node_memory_MemTotal_bytes 2048000
            node_memory_MemAvailable_bytes 1024000
            node_hwmon_temp_celsius{chip="amdcpu_0",sensor="temp1"} 50
            node_hwmon_temp_celsius{chip="amdcpu_0",sensor="temp3"} 61
            node_hwmon_temp_celsius{chip="nvme_2",sensor="temp1"} 40
            node_hwmon_temp_celsius{chip="lpc_nct6798d",sensor="temp4"} 35
        """.trimIndent())
        assertEquals(1600L, p.cpu!!.total)
        assertEquals(61f, p.temps["amdcpu_0"]!!, 0f)
        assertEquals(listOf("CPU", "Chip", "Disk"), promTemps(p.temps).segments.map { it.name })
        assertEquals(50f, promMem(mapOf("MemTotal" to 2000L, "MemAvailable" to 1000L)).value!!, 0.01f) // no MemFree line
    }
}
