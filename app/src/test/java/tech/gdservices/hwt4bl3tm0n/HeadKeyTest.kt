package tech.gdservices.hwt4bl3tm0n

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadKeyTest {
    @Test fun rebuildsOnlyWhenSampleAxisOrSizeChange() {
        val k = HeadKey()
        assertTrue(k.stale(1, 10f, 100f, 50f))
        assertFalse(k.stale(1, 10f, 100f, 50f))
        assertTrue(k.stale(2, 10f, 100f, 50f))
        assertTrue(k.stale(2, 20f, 100f, 50f))
        assertTrue(k.stale(2, 20f, 120f, 50f))
        assertTrue(k.stale(2, 20f, 120f, 60f))
        assertFalse(k.stale(2, 20f, 120f, 60f))
    }
}
