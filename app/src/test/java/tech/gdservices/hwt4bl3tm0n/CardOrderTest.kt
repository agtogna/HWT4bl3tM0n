package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardOrderTest {
    private fun card(id: String) = Card(Metric(id, id, 1f), emptyList(), arrayOfNulls(SLOTS), 0, 0L, 0L)
    private fun ids(cs: List<Card>) = cs.map { it.metric.id }

    @Test fun orderCardsFollowsSavedIds() {
        assertEquals(listOf("c", "a", "b"), ids(orderCards(listOf(card("a"), card("b"), card("c")), listOf("c", "a", "b"))))
    }

    @Test fun unknownIdsGoLastInInputOrder() {
        assertEquals(listOf("b", "a", "c", "d"), ids(orderCards(listOf(card("a"), card("b"), card("c"), card("d")), listOf("b", "a"))))
    }

    @Test fun staleSavedIdsIgnored() {
        assertEquals(listOf("b", "a"), ids(orderCards(listOf(card("a"), card("b")), listOf("x", "b", "a"))))
    }

    @Test fun emptyOrderKeepsInput() {
        assertEquals(listOf("a", "b"), ids(orderCards(listOf(card("a"), card("b")), emptyList())))
    }

    @Test fun swapIdsSwapsDisplayedPositions() {
        assertEquals(listOf("c", "b", "a"), swapIds(emptyList(), listOf("a", "b", "c"), 0, 2))
    }

    @Test fun swapIdsKeepsStaleIds() {
        assertEquals(listOf("b", "a", "x"), swapIds(listOf("x", "a", "b"), listOf("a", "b"), 0, 1))
    }

    @Test fun swapIdsOutOfRangeOrEqualReturnsOrder() {
        val order = listOf("a", "b")
        assertTrue(order === swapIds(order, listOf("a", "b"), 0, 2))
        assertTrue(order === swapIds(order, listOf("a", "b"), -1, 1))
        assertTrue(order === swapIds(order, listOf("a", "b"), 1, 1))
    }

    @Test fun codecRoundTripsAndHandlesEmpty() {
        assertEquals(emptyList<String>(), decodeOrder(null))
        assertEquals(emptyList<String>(), decodeOrder(""))
        assertEquals(emptyList<String>(), decodeOrder("  "))
        assertEquals(listOf("a", "b"), decodeOrder(encodeOrder(listOf("a", "b"))))
    }
}
