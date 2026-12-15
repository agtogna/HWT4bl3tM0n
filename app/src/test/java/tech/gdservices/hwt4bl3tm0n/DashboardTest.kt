package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DashboardTest {
    private fun metric(value: Float?, segs: List<Segment>) = Metric("m", "M", value, segments = segs)
    private val two = listOf(Segment("a", 10f, 0), Segment("b", 20f, 0), Segment("hidden", 70f, 0, chart = false))

    private fun feed(vararg ms: Metric): Card {
        var cards = emptyList<Card>()
        ms.forEach { cards = nextCards(cards, listOf(it), 0L) }
        return cards.single()
    }

    @Test fun liveNeedsOneReadableMetric() {
        assertEquals(false, isLive(emptyList()))
        assertEquals(false, isLive(listOf(metric(null, two), metric(null, two))))
        assertEquals(true, isLive(listOf(metric(null, two), metric(0f, two))))
    }

    @Test fun drainedOnlyWhenBodyEndsWithin4KiB() {
        assertEquals(true, drained(null))
        assertEquals(true, drained(ByteArray(0).inputStream()))
        assertEquals(true, drained(ByteArray(100).inputStream()))
        assertEquals(false, drained(ByteArray(5000).inputStream()))
    }

    @Test fun firstSampleWritesSlotZeroWithStackedLevels() {
        val c = feed(metric(30f, two))
        assertEquals(1, c.head)
        assertEquals(0L, c.seq)
        assertEquals(listOf(10f, 30f), c.slots[0]!!.cum.toList())
    }

    @Test fun headWrapsAndSeqKeepsCounting() {
        val c = feed(*Array(SLOTS + 2) { metric(30f, two) })
        assertEquals(2, c.head)
        assertEquals(SLOTS + 1L, c.seq)
        assertNotNull(c.slots[SLOTS - 1])
    }

    @Test fun unreadableSampleStoresNullAndKeepsSegments() {
        val c = feed(metric(30f, two), metric(null, emptyList()))
        assertNull(c.slots[1])
        assertNotNull(c.slots[0])
        assertEquals(two, c.segs)
    }
}
