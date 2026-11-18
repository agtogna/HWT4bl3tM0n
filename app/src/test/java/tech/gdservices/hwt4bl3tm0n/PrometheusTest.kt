package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
