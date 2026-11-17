package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTest {
    private fun card(max: Float?, vararg peaks: Float, seq: Long = 0L): Card {
        val slots = arrayOfNulls<Sample>(SLOTS)
        peaks.forEachIndexed { i, v -> slots[i] = Sample(floatArrayOf(v / 2, v)) }
        return Card(Metric("m", "m", 0f, max = max), emptyList(), slots, peaks.size, 0L, seq)
    }

    @Test fun niceMaxSteps() {
        assertEquals(1f, niceMax(0f), 0f)
        assertEquals(1f, niceMax(1f), 0f)
        assertEquals(2f, niceMax(1.1f), 0f)
        assertEquals(5f, niceMax(3f), 0f)
        assertEquals(10f, niceMax(5.1f), 0f)
    }

    @Test fun fixedMaxIgnoresData() = assertEquals(100f, card(100f, 3f, 900f).yMax(), 0f)

    @Test fun autoMaxUsesPeakWithHeadroom() = assertEquals(5f, card(null, 1f, 4f, 2f).yMax(), 0f)

    @Test fun sweepChangesOnlyAtTheWrap() {
        assertEquals(0L, card(100f, seq = 0L).sweep())
        assertEquals(0L, card(100f, seq = SLOTS - 1L).sweep())
        assertEquals(1L, card(100f, seq = SLOTS.toLong()).sweep())
        assertEquals(3L, card(100f, seq = 3L * SLOTS + 7).sweep())
    }

    @Test fun levelGapsAreNaNAndMissingLevelsAreZero() {
        val c = card(100f, 4f)
        assertEquals(4f, c.level(0, 1), 0f)
        assertEquals(0f, c.level(0, 5), 0f)
        assertTrue(c.level(1, 0).isNaN())
        assertTrue(c.level(-1, 0).isNaN())
    }
}
