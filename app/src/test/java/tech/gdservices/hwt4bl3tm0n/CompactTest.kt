package tech.gdservices.hwt4bl3tm0n

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun framed(id: String, lines: List<String>): String = ("L$id\n" + lines.joinToString("") { it + "\n" }).let { it + "C" + crcHex(it) + "\n" }

class CompactTest {
    private val keys = listOf("node_memory_MemTotal_bytes", "node_hwmon_temp_celsius{chip=\"coretemp\",sensor=\"temp1\"}")
    private val layoutId = crcHex(keys.joinToString("") { it + "\n" })
    private val layout = framed(layoutId, keys)
    private fun compact(vararg v: String, id: String = layoutId) = framed(id, v.toList())

    @Test fun framedBodyChecksItsCrc() {
        val f = parseFramed(compact("2048000", "45"))!!
        assertEquals(layoutId, f.id)
        assertEquals(listOf("2048000", "45"), f.lines)
        assertNull(parseFramed(compact("2048000", "45").replace("45", "46"))) // a changed byte
        assertNull(parseFramed("L$layoutId\n1\n")) // no C line
        assertNull(parseFramed(""))
    }

    @Test fun pollsCompactAndFetchesTheLayoutOnce() = runBlocking {
        val asked = ArrayList<String>()
        val src = PrometheusMetricSource("http://pc/metrics", now = { System.nanoTime() / 1_000_000 }, get = { u, _ ->
            asked += u.substringAfterLast('/')
            when (u.substringAfterLast('/')) { "metrics_layout" -> layout; "metrics_compact" -> compact("2048000", "45"); else -> null }
        })
        val out = src.metrics().take(2).toList()
        assertEquals(45f, out[1].first { it.id == "temp" }.value!!, 0f)
        assertEquals(1, asked.count { it == "metrics_layout" })
        assertTrue(asked.count { it == "metrics_compact" } >= 2)
        assertTrue("metrics" !in asked)
        assertEquals("node_memory_MemTotal_bytes 2048000", src.raw.value.first())
        assertNull(src.full.value) // /metrics_full answered 404
    }

    @Test fun aChangedLayoutIdFetchesTheLayoutAgain() = runBlocking {
        var layouts = 0
        val keys2 = keys + "node_hwmon_fan_rpm{chip=\"lpc\",sensor=\"fan1\"}"
        val id2 = crcHex(keys2.joinToString("") { it + "\n" })
        val src = PrometheusMetricSource("http://pc/metrics", now = { System.nanoTime() / 1_000_000 }, get = { u, _ ->
            when (u.substringAfterLast('/')) {
                "metrics_layout" -> if (layouts++ == 0) layout else framed(id2, keys2)
                "metrics_compact" -> if (layouts == 0) compact("2048000", "45") else compact("2048000", "45", "900", id = id2)
                else -> null
            }
        })
        val out = src.metrics().take(2).toList()
        assertEquals(900f, out[1].first { it.id == "fan" }.value!!, 0f)
        assertEquals(2, layouts)
    }

    @Test fun aBadCrcOrMissingCompactFallsBackToPlainMetrics() = runBlocking {
        val plain = "node_hwmon_temp_celsius{chip=\"coretemp\",sensor=\"temp1\"} 50\n"
        val src = PrometheusMetricSource("http://pc/metrics", now = { System.nanoTime() / 1_000_000 }, get = { u, _ ->
            when (u.substringAfterLast('/')) { "metrics_layout" -> layout; "metrics_compact" -> compact("2048000", "45").replace("45", "99"); "metrics" -> plain; else -> null }
        })
        assertEquals(50f, src.metrics().take(1).toList()[0].first { it.id == "temp" }.value!!, 0f)
    }

    @Test fun fullIsOfferedOnlyWhenAnsweredAndFetchedOnlyWhileWanted() = runBlocking {
        var fulls = 0
        val plain = "node_hwmon_temp_celsius{chip=\"coretemp\",sensor=\"temp1\"} 50\n"
        val src = PrometheusMetricSource("http://pc/metrics", now = { System.nanoTime() / 1_000_000 }, get = { u, _ ->
            when (u.substringAfterLast('/')) { "metrics" -> plain; "metrics_full" -> { fulls++; "# HELP x\nnode_hwmon_in_volts{chip=\"a\",sensor=\"in0\"} 1.2\n\nfoo 1\n" }; else -> null }
        })
        src.metrics().take(2).toList()
        assertEquals(1, fulls) // the probe, the full page is not on screen
        assertEquals(listOf("node_hwmon_in_volts{chip=\"a\",sensor=\"in0\"} 1.2", "foo 1"), src.full.value)
        src.wantFull(true)
        src.metrics().take(1).toList()
        assertEquals(2, fulls) // the new flow probes again; that fetch is also the one for the page that just came on screen
        assertNotNull(src.full.value)
    }
}
