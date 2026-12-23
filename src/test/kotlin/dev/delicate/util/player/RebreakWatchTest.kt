package dev.delicate.util.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RebreakWatchTest {
    private val arm = RebreakWatch.ARM_TICKS
    private val rtt = 120.0
    private val tickMs = 50.0
    private val due = 1_000L + 120 + 2 * 50

    @Test
    fun `a finish stays in flight until its air comes back`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        assertEquals(7, watch.sequence)
        // Ticks go by with the block still standing to us: no second finish may follow it to Grim's air.
        repeat(5) { assertTrue(watch.inFlight) }
        watch.opened(tick = 13)
        assertFalse(watch.inFlight)
        assertFalse(watch.failed(nowMs = 9_999, rttMs = rtt, tickMs = tickMs, pongs = 99, pingSilent = false))
    }

    @Test
    fun `a finish still standing a round trip and two ticks after it is refused`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.answer(answered = true, pongs = 42)
        // The answer is in early, but a round trip and two ticks have not gone by.
        assertFalse(watch.failed(nowMs = due - 1, rttMs = rtt, tickMs = tickMs, pongs = 43, pingSilent = false))
        assertTrue(watch.failed(nowMs = due, rttMs = rtt, tickMs = tickMs, pongs = 43, pingSilent = false))
        // Still in flight: no second finish goes, only the fresh dig.
        assertTrue(watch.inFlight)
    }

    @Test
    fun `a fresh dig waits for a pong after the answer, as Grim has its own air until then`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.answer(answered = false, pongs = 41)
        assertFalse(watch.failed(nowMs = due + 50, rttMs = rtt, tickMs = tickMs, pongs = 41, pingSilent = false))
        watch.answer(answered = true, pongs = 42)
        assertFalse(watch.failed(nowMs = due + 50, rttMs = rtt, tickMs = tickMs, pongs = 42, pingSilent = false))
        assertTrue(watch.failed(nowMs = due + 50, rttMs = rtt, tickMs = tickMs, pongs = 43, pingSilent = false))
    }

    @Test
    fun `without transactions the answer alone is enough`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.answer(answered = true, pongs = 0)
        assertTrue(watch.failed(nowMs = due, rttMs = rtt, tickMs = tickMs, pongs = 0, pingSilent = true))
    }

    @Test
    fun `a finish never answered is given up a second past the round trip`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        assertFalse(watch.failed(nowMs = 1_000 + 120 + 999, rttMs = rtt, tickMs = tickMs, pongs = 50, pingSilent = false))
        assertTrue(watch.failed(nowMs = 1_000 + 120 + 1_000, rttMs = rtt, tickMs = tickMs, pongs = 50, pingSilent = false))
    }

    @Test
    fun `an answer to an older finish does not count for the next`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.answer(answered = true, pongs = 42)
        watch.opened(tick = 12)
        watch.refilled(tick = 14, pongs = 44)
        watch.sent(nowMs = 2_000, tick = 15, sequence = 9)
        assertFalse(watch.failed(nowMs = 2_000 + 120 + 100, rttMs = rtt, tickMs = tickMs, pongs = 50, pingSilent = false))
    }

    @Test
    fun `a block back while the finish is in flight is its own block, not one put back`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.refilled(tick = 11, pongs = 40)
        watch.opened(tick = 12)
        assertFalse(watch.refillSeen(pongs = 99, pingSilent = false))
    }

    @Test
    fun `a block put back is broken only after a pong has followed its update`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.opened(tick = 12)
        watch.refilled(tick = 14, pongs = 50)
        // The update came in the same batch as Grim's transaction: Grim has the air until that is answered.
        assertFalse(watch.refillSeen(pongs = 50, pingSilent = false))
        assertTrue(watch.refillSeen(pongs = 51, pingSilent = false))
        // Seen again by the tick, it keeps the pong count of the first sighting.
        watch.refilled(tick = 15, pongs = 51)
        assertTrue(watch.refillSeen(pongs = 51, pingSilent = false))
    }

    @Test
    fun `a block put back straight after a ping is in Grim's world already`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.opened(tick = 12)
        // Grim sends its ping just ahead of the change, and the client answers it before handling the change.
        watch.refilled(tick = 14, pongs = 50, afterPing = true)
        assertTrue(watch.refillSeen(pongs = 50, pingSilent = false))
        // The next block put back is judged afresh.
        watch.sent(nowMs = 2_000, tick = 15, sequence = 8)
        watch.opened(tick = 16)
        watch.refilled(tick = 18, pongs = 52)
        assertFalse(watch.refillSeen(pongs = 52, pingSilent = false))
    }

    @Test
    fun `with no transactions a block put back can be broken at once`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.opened(tick = 12)
        watch.refilled(tick = 14, pongs = 0)
        assertTrue(watch.refillSeen(pongs = 0, pingSilent = true))
    }

    @Test
    fun `the tool waits from the finish, then from the air, for a bounded time`() {
        val watch = RebreakWatch()
        assertFalse(watch.armed(0))
        watch.sent(nowMs = 1_000, tick = 100, sequence = 7)
        assertTrue(watch.armed(100))
        // The spot turns to air a few ticks later and stays open: the hold counts from the first tick it is open.
        watch.opened(tick = 103)
        repeat(10) { watch.opened(tick = 104 + it) }
        assertTrue(watch.armed(103 + arm))
        assertFalse(watch.armed(104 + arm))
    }

    @Test
    fun `a block put back and each rebreak arm it again`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 100, sequence = 7)
        watch.opened(tick = 102)
        watch.refilled(tick = 110 + arm, pongs = 5)
        assertTrue(watch.armed(110 + 2 * arm))
        watch.sent(nowMs = 3_000, tick = 112 + 2 * arm, sequence = 8)
        assertTrue(watch.armed(112 + 3 * arm))
        assertFalse(watch.armed(113 + 3 * arm))
    }

    @Test
    fun `a tool swapped in for a block put back stays until its STOP goes out`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        // The dig's own finish in flight and the open spot are no rebreak yet: the swap goes back.
        assertFalse(watch.keepsSwap(tick = 11, standing = true))
        watch.opened(tick = 12)
        assertFalse(watch.keepsSwap(tick = 13, standing = false))
        watch.refilled(tick = 14, pongs = 5)
        assertTrue(watch.keepsSwap(tick = 15, standing = true))
        assertFalse(watch.keepsSwap(tick = 15, standing = false))
        watch.sent(nowMs = 2_000, tick = 16, sequence = 8)
        assertFalse(watch.keepsSwap(tick = 17, standing = true))
    }

    @Test
    fun `a swapped tool goes back once the block put back has waited past the hold`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.opened(tick = 12)
        watch.refilled(tick = 14, pongs = 5)
        assertTrue(watch.keepsSwap(tick = 14 + arm, standing = true))
        assertFalse(watch.keepsSwap(tick = 15 + arm, standing = true))
    }

    @Test
    fun `reset forgets the spot`() {
        val watch = RebreakWatch()
        watch.sent(nowMs = 1_000, tick = 10, sequence = 7)
        watch.reset()
        assertFalse(watch.inFlight)
        assertFalse(watch.armed(10))
        assertEquals(-1, watch.sequence)
    }
}
