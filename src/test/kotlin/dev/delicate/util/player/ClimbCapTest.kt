package dev.delicate.util.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClimbCapTest {
    /** [ticks] readings of [theirs] against [ours]; the cap's answer after the last. */
    private fun ClimbCap.read(
        ours: Double,
        theirs: Double,
        ticks: Int = ClimbCap.SETTLE_TICKS,
    ): Boolean = (1..ticks).map { capped(ours, theirs) }.last()

    @Test
    fun `a pursuer no faster across caps the climb once it has read so for a while`() {
        val cap = ClimbCap()
        assertFalse(cap.read(2.13, 2.0, ClimbCap.SETTLE_TICKS - 1))
        assertTrue(cap.capped(2.13, 2.0))
        // As fast as we are (the same Speed): a level flee keeps it off, so the climb can stop.
        assertTrue(ClimbCap().read(2.7755592, 2.7755592))
    }

    @Test
    fun `one faster across keeps the climb going, even once it only matches us from right under us`() {
        assertFalse(ClimbCap().read(2.13, 2.3, 100))
        assertFalse(ClimbCap().read(2.13, 2.17, 100))
        val under = ClimbCap()
        assertFalse(under.read(2.13, 2.3, 5))
        assertFalse(under.read(2.13, 2.1, 100))
    }

    @Test
    fun `a dropped reading changes nothing`() {
        val climbing = ClimbCap()
        assertFalse(climbing.read(2.13, 0.0, 40))
        assertFalse(climbing.read(2.13, 2.3, 20))
        assertFalse(climbing.read(2.13, 0.0, 40))
        val capped = ClimbCap()
        assertTrue(capped.read(2.13, 2.0))
        assertTrue(capped.read(2.13, 0.0, 40))
    }

    @Test
    fun `once capped it takes them clearly faster to lift it`() {
        val cap = ClimbCap()
        assertTrue(cap.read(2.13, 2.0))
        // Up to 3 % faster than us the cap holds.
        assertTrue(cap.read(2.13, 2.19, 20))
        assertFalse(cap.capped(2.13, 2.20))
        // Seen that fast, it stays faster while they are under us.
        assertFalse(cap.read(2.13, 2.0, 40))
    }

    @Test
    fun `no one below forgets the cap and the speed seen`() {
        val cap = ClimbCap()
        assertFalse(cap.read(2.13, 2.3, 20))
        cap.reset()
        assertTrue(cap.read(2.13, 2.0))
    }
}
