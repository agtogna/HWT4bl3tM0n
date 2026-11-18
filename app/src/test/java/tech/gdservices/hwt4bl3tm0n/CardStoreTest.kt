package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardStoreTest {
    private fun card(id: String): Card {
        val slots = arrayOfNulls<Sample>(SLOTS)
        slots[0] = Sample(floatArrayOf(1f, 3f)); slots[2] = Sample(floatArrayOf(7f))
        return Card(Metric(id, "label", 5f), listOf(Segment("a", 1f, 0xFF112233, chart = false, legend = true)), slots, 3, 0L, 42L, 500f)
    }

    @Test fun roundTripKeepsBufferHeadSeqAxisAndSegments() {
        val out = decodeCards(encodeCards(listOf(card("cpu"), card("mem"))), 9L)
        assertEquals(listOf("cpu", "mem"), out.map { it.metric.id })
        val c = out[0]
        assertEquals(3, c.head); assertEquals(42L, c.seq); assertEquals(500f, c.yHi, 0f); assertEquals(9L, c.t)
        assertArrayEquals(floatArrayOf(1f, 3f), c.slots[0]!!.cum, 0f)
        assertNull(c.slots[1]); assertArrayEquals(floatArrayOf(7f), c.slots[2]!!.cum, 0f)
        assertEquals(Segment("a", 1f, 0xFF112233, chart = false, legend = true), c.segs.single())
    }

    @Test fun oldSweepIsOldestFirstWithHeadAtZeroAndTheNextSampleStartingASweep() {
        val c = card("cpu").asOldSweep() // head 3: slot 0 is the oldest of the buffer's 117 later ones, slot 2 the newest
        assertEquals(0, c.head)
        assertArrayEquals(floatArrayOf(1f, 3f), c.slots[SLOTS - 3]!!.cum, 0f)
        assertArrayEquals(floatArrayOf(7f), c.slots[SLOTS - 1]!!.cum, 0f)
        assertEquals(SLOTS - 1L, c.seq) // 42 is in sweep 0; the next sample is seq SLOTS, sweep 1
        assertEquals(1L, nextCards(listOf(c), listOf(Metric("cpu", "label", 5f)), 0L)[0].sweep())
        assertEquals(1, nextCards(listOf(c), listOf(Metric("cpu", "label", 5f)), 0L)[0].head)
    }

    @Test fun corruptOrForeignBytesDecodeToNothing() {
        assertTrue(decodeCards(byteArrayOf(), 0L).isEmpty())
        assertTrue(decodeCards(byteArrayOf(1, 2, 3, 4, 5), 0L).isEmpty())
        val good = encodeCards(listOf(card("cpu")))
        assertTrue(decodeCards(good.copyOf(good.size / 2), 0L).isEmpty())
    }
}
