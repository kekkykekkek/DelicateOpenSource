package dev.delicate.util.anticheat

import kotlin.test.Test
import kotlin.test.assertEquals

class RateMeterTest {
    /** NCP's `fight.attackfrequency` windows and limits, as NcpModel uses them. */
    private fun attacks() = RateMeter("AttackFrequency", longArrayOf(500, 1000, 2000, 4000, 8000), intArrayOf(8, 15, 30, 60, 95), 100L)

    @Test
    fun `a burst fills the shortest window first`() {
        val meter = attacks()
        repeat(8) { meter.record(1_000L + it * 10L) }
        assertEquals(-1, meter.overfilled(1_100L, 0, 0L))
        assertEquals(0, meter.overfilled(1_100L, 1, 0L))
    }

    @Test
    fun `a steady pace under every limit never overfills`() {
        val meter = attacks()
        // One attack every 100 ms is 5 per 500 ms and 80 per 8 s: under all five limits.
        for (i in 0 until 200) {
            val now = i * 100L
            assertEquals(-1, meter.overfilled(now, 1, 0L), "at $now ms")
            meter.record(now)
        }
    }

    @Test
    fun `a pace too fast for a long window is caught by that window`() {
        val meter = attacks()
        // Every 50 ms is 10 per 500 ms: over the 8 at once.
        for (i in 0 until 10) meter.record(i * 50L)
        assertEquals(0, meter.overfilled(450L, 0, 0L))
    }

    @Test
    fun `stretching the windows counts packets that may bunch up on the way`() {
        val meter = RateMeter("FastClick", longArrayOf(200), intArrayOf(4), 100L)
        repeat(4) { meter.record(it * 60L) }
        // At 290 ms the first click is 290 ms old: outside 200, inside 200 stretched by the 100 kept as slack.
        assertEquals(-1, meter.overfilled(290L, 1, 0L))
        assertEquals(0, meter.overfilled(290L, 1, 100L))
    }

    @Test
    fun `old stamps age out`() {
        val meter = RateMeter("FastClick", longArrayOf(200), intArrayOf(4), 100L)
        repeat(4) { meter.record(it * 10L) }
        assertEquals(0, meter.overfilled(40L, 1, 0L))
        assertEquals(-1, meter.overfilled(1_000L, 1, 0L))
        assertEquals("0 in 200 ms, limit 4", meter.describe(0, 1_000L))
    }
}
