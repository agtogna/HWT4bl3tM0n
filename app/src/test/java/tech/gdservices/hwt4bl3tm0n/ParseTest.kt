package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParseTest {
    @Test fun meminfo() {
        val m = parseMeminfo(listOf("MemTotal:        1000 kB", "HugePages_Total:       0", "Slab:   42 kB"))
        assertEquals(1000L, m.getValue("MemTotal"))
        assertEquals(0L, m.getValue("HugePages_Total"))
        assertEquals(42L, m.getValue("Slab"))
    }

    @Test fun diskstatsPicksSectorsReadAndWritten() {
        val lines = sequenceOf(
            "   1       0 ram0 0 0 0 0 0 0 0 0 0 0 0",
            " 179       0 mmcblk0 10 0 111 0 20 0 222 0 0 0 0",
        )
        assertEquals(listOf(111L, 222L), parseDiskstats(lines)!!.toList())
    }

    @Test fun diskstatsMissingDevice() = assertNull(parseDiskstats(sequenceOf("8 0 sda 1 0 2 0 3 0 4 0 0 0 0")))

    @Test fun usedPercent() {
        assertEquals(25f, usedPercent(200, 150)!!, 0f)
        assertNull(usedPercent(0, 0))
    }
}
