package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuTest {
    @Test fun split() {
        val a = CpuTimes(user = 100, sys = 100, iowait = 100, total = 1000)
        val b = CpuTimes(user = 200, sys = 200, iowait = 200, total = 1400) // +100 each of usr/sys/idle/iow
        val s = cpuSplit(a, b)!!
        assertEquals(listOf(25f, 25f, 25f, 25f), s.toList())
    }
    @Test fun noElapsed() {
        val a = CpuTimes(1, 1, 1, 5)
        assertNull(cpuSplit(a, a))
    }
    @Test fun counterGoingBackwardsNeverGivesNegative() {
        val a = CpuTimes(user = 100, sys = 100, iowait = 100, total = 1000)
        val b = CpuTimes(user = 200, sys = 200, iowait = 50, total = 1350) // iowait went backwards
        assertTrue(cpuSplit(a, b)!!.all { it >= 0f })
    }
}
