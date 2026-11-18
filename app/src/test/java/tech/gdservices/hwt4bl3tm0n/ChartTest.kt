package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTest {
    private fun card(max: Float?, vararg peaks: Float, seq: Long = 0L, axisStart: Float? = null): Card {
        val slots = arrayOfNulls<Sample>(SLOTS)
        peaks.forEachIndexed { i, v -> slots[i] = Sample(floatArrayOf(v / 2, v)) }
        return Card(Metric("m", "m", 0f, max = max, axisStart = axisStart), emptyList(), slots, peaks.size, 0L, seq)
    }

    @Test fun niceMaxSteps() {
        assertEquals(1f, niceMax(0f), 0f)
        assertEquals(1f, niceMax(1f), 0f)
        assertEquals(2f, niceMax(1.1f), 0f)
        assertEquals(3f, niceMax(3f), 0f)
        assertEquals(3f, niceMax(2520f / 1000f), 0f)
        assertEquals(6f, niceMax(5.1f), 0f)
        assertEquals(10f, niceMax(8.1f), 0f)
    }

    @Test fun fixedMaxIgnoresData() = assertEquals(100f, card(100f, 3f, 900f).yMax(), 0f)

    @Test fun autoMaxUsesPeakWithHeadroom() = assertEquals(5f, card(null, 1f, 4f, 2f).yMax(), 0f)

    @Test fun axisStartIsTheFloorAndTheAxisGrowsPastIt() {
        assertEquals(100f, card(100f, 3f, 40f, axisStart = 100f).yMax(), 0f)
        assertEquals(200f, card(100f, 3f, 120f, axisStart = 100f).yMax(), 0f)
        assertEquals(1500f, card(null, 3f, 1400f, axisStart = 1500f).yMax(), 0f)
        assertEquals(2000f, card(null, 3f, 1700f, axisStart = 1500f).yMax(), 0f)
    }

    @Test fun axisHalvesItsUnneededRangeOncePerSweep() {
        fun m(v: Float) = Metric("m", "m", v, max = null, segments = listOf(Segment("a", v, 0L)))
        var cards = nextCards(emptyList(), listOf(m(300f)), 0L)
        assertEquals(400f, cards[0].yMax(), 0f)
        repeat(SLOTS) { cards = nextCards(cards, listOf(m(1f)), 0L) } // the 300 is still in slot 0 when the head wraps
        assertEquals(400f, cards[0].yMax(), 0f)
        for (want in listOf(300f, 200f, 2f)) { // need is 2: (400+2)/2 -> 300, (300+2)/2 -> 200, then rounding up stalls, so it drops to need
            repeat(SLOTS) { cards = nextCards(cards, listOf(m(1f)), 0L) }
            assertEquals(want, cards[0].yMax(), 0f)
        }
    }

    @Test fun axisKeepsItsScaleWhileTheSourceIsDown() {
        fun m(v: Float?) = Metric("m", "m", v, max = null, segments = if (v == null) emptyList() else listOf(Segment("a", v, 0L)))
        var cards = nextCards(emptyList(), listOf(m(300f)), 0L)
        repeat(SLOTS * 3) { cards = nextCards(cards, listOf(m(null)), 0L) } // the buffer is all unreadable by now
        assertEquals(400f, cards[0].yMax(), 0f)
    }

    @Test fun peaksAreTheLargestValuePerSegmentAndAreNotSaved() {
        fun m(v: Float) = Metric("m", "m", v, max = null, segments = listOf(Segment("a", v, 0L)))
        var cards = nextCards(emptyList(), listOf(m(3f)), 0L)
        cards = nextCards(cards, listOf(m(9f)), 0L)
        cards = nextCards(cards, listOf(m(1f)), 0L)
        assertEquals(9f, cards[0].peaks.getValue("a"), 0f)
        assertTrue(decodeCards(encodeCards(cards), 0L)[0].peaks.isEmpty())
    }

    @Test fun axisAndLegendUnits() {
        assertEquals("50\nC", fmtAxis(50f, " C"))
        assertEquals("12\nMB/s", fmtAxis(12f, " MB/s"))
        assertEquals("1450\nRPM", fmtAxis(1450f, " RPM"))
        assertEquals("50", fmtAxis(50f, "%"))
        assertEquals("0\nKB/s", fmtAxis(0f, " KB/s", 1000f))
        assertEquals("500\nKB/s", fmtAxis(500f, " KB/s", 1000f))
        assertEquals("1\nMB/s", fmtAxis(1000f, " KB/s", 2000f))
        assertEquals("3\nMB/s", fmtAxis(3000f, " KB/s", 3000f)) // not 3.0: the conversion must be exact
        assertEquals("1.5", fmtAxis(1500f, " KB/s", 3000f, withUnit = false))
        assertEquals("500", fmtAxis(500f, " KB/s", 1000f, withUnit = false))
    }

    @Test fun legendUsesTheBestUnit() {
        assertEquals("1.5 MB/s", fmt(1500f, " KB/s"))
        assertEquals("1000.0 KB/s", fmt(1000f, " KB/s")) // exactly 1 MB/s stays in the lower unit
        assertEquals("400.0 KB/s", fmt(0.4f, " MB/s"))
        assertEquals("1000.0 KB/s", fmt(999.96f, " KB/s")) // the unit follows the rounded number
        assertEquals("1000.0 KB/s", fmt(1000.04f, " KB/s"))
        assertEquals("2.0 GB/s", fmt(2e6f, " KB/s"))
    }

    @Test fun oldSweepIsTheLastCardBeforeTheWrap() {
        val a = card(100f, 1f, seq = 5L)
        val b = card(100f, 1f, 2f, seq = SLOTS - 1L)
        val c = card(100f, 3f, seq = SLOTS.toLong())
        val keep = OldSweep(a)
        assertSame(a, keep.update(a))
        assertSame(a, keep.update(b))
        assertSame(b, keep.update(c))
        assertSame(b, keep.update(c))
    }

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
