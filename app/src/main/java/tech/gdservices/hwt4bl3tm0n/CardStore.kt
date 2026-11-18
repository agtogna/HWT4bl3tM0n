package tech.gdservices.hwt4bl3tm0n

import android.os.SystemClock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

private const val STORE_VERSION = 3

/** Ring buffers of every card as bytes: id, head, seq, yHi, segs and the SLOTS samples. The metric itself is not kept, live data brings it back. */
internal fun encodeCards(cards: List<Card>): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { o ->
        o.writeInt(STORE_VERSION); o.writeInt(SLOTS) // a file saved with another SLOTS is rejected, so changing SLOTS needs no version bump
        o.writeInt(cards.size)
        for (c in cards) {
            o.writeUTF(c.metric.id); o.writeInt(c.head); o.writeLong(c.seq); o.writeFloat(c.yHi)
            o.writeInt(c.segs.size)
            for (s in c.segs) { o.writeUTF(s.name); o.writeFloat(s.value); o.writeLong(s.color); o.writeBoolean(s.chart); o.writeBoolean(s.legend) }
            for (s in c.slots) {
                o.writeInt(s?.cum?.size ?: -1)
                s?.cum?.forEach(o::writeFloat)
            }
        }
    }
    return bytes.toByteArray()
}

/** Cards with a placeholder metric (only its id is used until live data replaces it); empty on any corrupt or foreign file. */
internal fun decodeCards(bytes: ByteArray, t: Long): List<Card> = runCatching {
    DataInputStream(ByteArrayInputStream(bytes)).use { i ->
        require(i.readInt() == STORE_VERSION && i.readInt() == SLOTS)
        List(i.readInt().also { require(it in 0..64) }) {
            val id = i.readUTF()
            val head = i.readInt().also { require(it in 0 until SLOTS) }
            val seq = i.readLong(); val yHi = i.readFloat()
            val segs = List(i.readInt().also { require(it in 0..64) }) { Segment(i.readUTF(), i.readFloat(), i.readLong(), i.readBoolean(), i.readBoolean()) }
            val slots = Array(SLOTS) { i.readInt().also { n -> require(n in -1..64) }.let { n -> if (n < 0) null else Sample(FloatArray(n) { i.readFloat() }) } }
            Card(Metric(id, id, null), segs, slots, head, t, seq, yHi)
        }
    }
}.getOrDefault(emptyList())

/**
 * The same samples as the previous sweep: oldest first, head back at slot 0, seq set so the next sample starts a new sweep (head == (seq + 1) % SLOTS holds),
 * so the chart draws them dimmed and the live sweep overwrites them from the left.
 */
internal fun Card.asOldSweep() = Card(metric, segs, Array(SLOTS) { slots[(head + it) % SLOTS] }, 0, t, (seq / SLOTS) * SLOTS + SLOTS - 1, yHi)

/** The last cards on disk, so a restart can show them as the old sweep. */
class CardStore(private val file: File) {
    fun load(): List<Card> = runCatching { decodeCards(file.readBytes(), SystemClock.uptimeMillis()).map { it.asOldSweep() } }.getOrDefault(emptyList())

    /** Via a temp file and a rename, so a kill mid-write leaves the previous file intact. */
    fun save(cards: List<Card>) {
        if (cards.isEmpty()) return
        runCatching { File(file.path + ".tmp").also { it.writeBytes(encodeCards(cards)) }.renameTo(file) }
    }
}
