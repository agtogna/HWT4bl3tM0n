package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuTest {
    @Test fun split() {
        val a = parseCpuLine("cpu  100 0 100 700 100 0 0 0 0 0")!!   // total 1000
        val b = parseCpuLine("cpu  200 0 200 800 200 0 0 0 0 0")!!   // total 1400, +100 each of usr/sys/idle/iow
        val s = cpuSplit(a, b)!!
        assertEquals(listOf(25f, 25f, 25f, 25f), s.toList())
    }
    @Test fun badInput() {
        assertNull(parseCpuLine("cpu0 1 2 3"))
        assertNull(parseCpuLine(""))
    }
    @Test fun noElapsed() {
        val a = parseCpuLine("cpu 1 1 1 1 1")!!
        assertNull(cpuSplit(a, a))
    }
    @Test fun counterGoingBackwardsNeverGivesNegative() {
        val a = parseCpuLine("cpu  100 0 100 700 100 0 0 0")!!
        val b = parseCpuLine("cpu  200 0 200 800 50 0 0 0")!!   // iowait went backwards
        assertTrue(cpuSplit(a, b)!!.all { it >= 0f })
    }
}
