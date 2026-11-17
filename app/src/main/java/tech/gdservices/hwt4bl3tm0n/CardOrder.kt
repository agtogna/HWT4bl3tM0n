package tech.gdservices.hwt4bl3tm0n

/** Cards whose id is in [order] first, in that sequence; the rest after, in input order. */
internal fun orderCards(cards: List<Card>, order: List<String>): List<Card> =
    cards.sortedBy { c -> order.indexOf(c.metric.id).let { if (it < 0) Int.MAX_VALUE else it } }

/** [shown] with positions [a] and [b] swapped, then saved ids not on screen; [order] if an index is invalid. */
internal fun swapIds(order: List<String>, shown: List<String>, a: Int, b: Int): List<String> {
    if (a == b || a !in shown.indices || b !in shown.indices) return order
    val swapped = shown.toMutableList().also { it[a] = shown[b]; it[b] = shown[a] }
    return swapped + order.filter { it !in shown }
}

internal fun encodeOrder(order: List<String>): String = order.joinToString(",")

internal fun decodeOrder(s: String?): List<String> = s.orEmpty().split(",").filter { it.isNotBlank() }
