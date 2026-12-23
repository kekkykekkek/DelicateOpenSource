package dev.delicate.util.player

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class FleeHeightsTest {
    @AfterTest
    fun letGo() = FleeHeights.clearClaims()

    @Test
    fun `claims from two modules keep the flight inside both`() {
        FleeHeights.claim("avoid", -48.0..476.0)
        FleeHeights.claim("arrow", 100.0..479.0)
        assertEquals(100.0..476.0, FleeHeights.claimed)
        FleeHeights.claim("arrow", null)
        assertEquals(-48.0..476.0, FleeHeights.claimed)
        FleeHeights.claim("avoid", null)
        assertEquals(FleeHeights.ANY, FleeHeights.claimed)
    }

    @Test
    fun `a floor over the other's ceiling gives the ceiling`() {
        FleeHeights.claim("a", 300.0..400.0)
        FleeHeights.claim("b", 100.0..200.0)
        assertEquals(200.0..200.0, FleeHeights.claimed)
    }

    @Test
    fun `the band turns short of Max Height and keeps over Min Height and the world's floor`() {
        // Defaults: Max 480, Min -64 (off), a world from -64 kept 16 over its bottom.
        assertEquals(-48.0 to 476.0, FleeHeights.band(-64.0, -48.0, 480.0, 4.0))
        assertEquals(104.0 to 476.0, FleeHeights.band(100.0, -48.0, 480.0, 4.0))
        // Min Height over Max Height: one height, the ceiling's.
        assertEquals(476.0 to 476.0, FleeHeights.band(500.0, -48.0, 480.0, 4.0))
    }

    @Test
    fun `every climb room clamps to Max Height`() {
        val top = FleeHeights.band(-64.0, -48.0, 480.0, 4.0).second
        assertEquals(327.0, FleeHeights.ceiling(199.0, 128.0, top))
        assertEquals(476.0, FleeHeights.ceiling(400.0, 128.0, top))
        // The open-ended climb from a pursuer faster across stops at the ceiling too.
        assertEquals(476.0, FleeHeights.ceiling(199.0, Double.POSITIVE_INFINITY, top))
        // Raised to 2000, the same climb has room to keep going.
        assertEquals(1996.0, FleeHeights.ceiling(199.0, Double.POSITIVE_INFINITY, FleeHeights.band(-64.0, -48.0, 2000.0, 4.0).second))
    }
}
