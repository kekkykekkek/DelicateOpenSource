package dev.delicate.util.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpeedRampTest {
    private val floor = 1.5
    private val top = 15.0
    private val rate = 0.5

    /** Builds [ramp] up to [to] (or as far as it may go) at [nowMs]. */
    private fun build(
        ramp: SpeedRamp,
        nowMs: Long,
        to: Double = top,
    ) {
        repeat(200) { ramp.next(floor, to, rate, nowMs) }
    }

    /** Builds to full speed before each setback of [back] blocks, at each time in [at]. */
    private fun setbacks(
        ramp: SpeedRamp,
        back: Double,
        vararg at: Long,
        to: Double = top,
    ) {
        for (t in at) {
            build(ramp, t, to)
            ramp.setBack(floor, back, t)
        }
    }

    @Test
    fun `starts at the set speed, then grows by the rate each tick`() {
        val ramp = SpeedRamp()
        assertEquals(floor, ramp.next(floor, top, rate, 0), 1e-9)
        assertEquals(floor + rate, ramp.next(floor, top, rate, 0), 1e-9)
        assertEquals(floor + 2 * rate, ramp.next(floor, top, rate, 0), 1e-9)
    }

    @Test
    fun `never grows past top speed`() {
        val ramp = SpeedRamp()
        build(ramp, 0)
        assertEquals(top, ramp.speed, 1e-9)
    }

    @Test
    fun `letting go starts it over from the set speed`() {
        val ramp = SpeedRamp()
        build(ramp, 0)
        ramp.reset()
        assertEquals(0.0, ramp.speed, 1e-9)
        assertEquals(floor, ramp.next(floor, top, rate, 0), 1e-9)
    }

    @Test
    fun `a single setback settles just under ten for a moment, then builds straight back`() {
        val ramp = SpeedRamp()
        build(ramp, 0)
        ramp.setBack(floor, 30.0, 1_000)
        assertEquals(9.95, ramp.speed, 1e-9)
        assertEquals(9.95, ramp.settleCap(1_199)!!, 1e-9)
        assertEquals(9.95, ramp.next(floor, top, rate, 1_150), 1e-9)
        assertEquals(null, ramp.settleCap(1_200))
        assertEquals(9.95 + rate, ramp.next(floor, top, rate, 1_200), 1e-9)
        build(ramp, 1_250)
        assertEquals(top, ramp.speed, 1e-9)
    }

    @Test
    fun `a setback while settling counts at the speed before it, not as a stricter server`() {
        val ramp = SpeedRamp()
        build(ramp, 0)
        ramp.setBack(floor, 30.0, 0)
        ramp.next(floor, top, rate, 50)
        ramp.setBack(floor, 30.0, 100)
        ramp.next(floor, top, rate, 150)
        ramp.setBack(floor, 30.0, 150)
        build(ramp, 2_000)
        assertEquals(top, ramp.speed, 1e-9)
    }

    @Test
    fun `a setback for a move already on its way does not start the settle over`() {
        val ramp = SpeedRamp()
        build(ramp, 0)
        ramp.setBack(floor, 30.0, 0)
        ramp.next(floor, top, rate, 50)
        ramp.setBack(floor, 30.0, 100)
        assertEquals(9.95, ramp.settleCap(199)!!, 1e-9)
        assertEquals(null, ramp.settleCap(200))
    }

    @Test
    fun `setbacks that keep coming under the line step a stricter server down`() {
        val ramp = SpeedRamp()
        build(ramp, 0)
        ramp.setBack(floor, 30.0, 0)
        for (t in 50L..5_000L step 50) {
            ramp.next(floor, top, rate, t)
            if (t % 100 == 0L) ramp.setBack(floor, 30.0, t)
        }
        assertTrue(ramp.speed < 9.95, "ended at ${ramp.speed}")
    }

    @Test
    fun `a move already worked out is cut to the cap in all, keeping its climb`() {
        val move = net.minecraft.world.phys.Vec3(3.0, 1.0, 4.0)
        val cut = SpeedRamp.within(move, 2.5)
        assertEquals(2.5, cut.length(), 1e-9)
        assertEquals(1.0, cut.y, 1e-9)
        assertEquals(0.75, cut.x / cut.z, 1e-9)
        kotlin.test.assertSame(move, SpeedRamp.within(move, 10.0))
    }

    @Test
    fun `a slower move flown for a combat module keeps the ramp one step above it`() {
        val ramp = SpeedRamp()
        repeat(30) { ramp.next(2.0, 15.0, 0.5, nowMs = 0L) }
        ramp.flew(net.minecraft.world.phys.Vec3(0.0, 0.0, 2.8), 2.0, 0.5)
        assertEquals(3.3, ramp.speed, 1e-9)
        assertEquals(3.8, ramp.next(2.0, 15.0, 0.5, nowMs = 0L), 1e-9)
    }

    @Test
    fun `a climb or dive on top of the built speed stays within it, and nothing is cut at the set speed`() {
        val ramp = SpeedRamp()
        repeat(30) { ramp.next(2.0, 9.95, 0.5, nowMs = 0L) }
        val dive = net.minecraft.world.phys.Vec3(0.0, -1.54, 9.95)
        assertEquals(9.95, ramp.bound(dive, 2.0, nowMs = 0L).length(), 1e-9)
        ramp.reset()
        ramp.next(2.0, 9.95, 0.5, nowMs = 0L)
        val slow = net.minecraft.world.phys.Vec3(0.0, -1.54, 2.0)
        kotlin.test.assertSame(slow, ramp.bound(slow, 2.0, nowMs = 0L))
    }

    @Test
    fun `a setback now and then at full speed never holds it back`() {
        val ramp = SpeedRamp()
        setbacks(ramp, 30.0, 0, 1_000, 2_000, 3_000, 4_000, 5_000, 6_000)
        build(ramp, 6_300)
        assertEquals(top, ramp.speed, 1e-9)
    }

    @Test
    fun `setbacks that cost more than flying fast gains hold it just under ten, then it builds again`() {
        val ramp = SpeedRamp()
        setbacks(ramp, 40.0, 0, 100, 200, 300)
        assertEquals(9.95, ramp.speed, 1e-9)
        build(ramp, 9_000)
        assertEquals(9.95, ramp.speed, 1e-9)
        build(ramp, 20_000)
        assertEquals(top, ramp.speed, 1e-9)
    }

    @Test
    fun `one setback soon after a hold ends brings it back at once`() {
        val ramp = SpeedRamp()
        setbacks(ramp, 40.0, 0, 100, 200, 300)
        build(ramp, 12_000)
        assertEquals(top, ramp.speed, 1e-9)
        ramp.setBack(floor, 10.0, 12_000)
        assertEquals(9.95, ramp.speed, 1e-9)
    }

    @Test
    fun `a run at or under ten takes a tenth off and lifts after quiet`() {
        val ramp = SpeedRamp()
        setbacks(ramp, 8.0, 0, 1_000, 2_000, to = 8.0)
        assertEquals(8.0 * 0.9, ramp.speed, 1e-9)
        build(ramp, 31_999, 8.0)
        assertEquals(8.0 * 0.9, ramp.speed, 1e-9)
        build(ramp, 32_000, 8.0)
        assertEquals(8.0, ramp.speed, 1e-9)
    }

    @Test
    fun `setbacks already on their way when it holds count for nothing`() {
        val ramp = SpeedRamp()
        setbacks(ramp, 40.0, 0, 100, 200, 300)
        setbacks(ramp, 40.0, 400, 500, 600)
        assertEquals(9.95, ramp.speed, 1e-9)
    }

    @Test
    fun `a teleport teaches nothing`() {
        val ramp = SpeedRamp()
        setbacks(ramp, 500.0, 0, 100, 200, 300, 400)
        assertEquals(top, ramp.speed, 1e-9)
    }

    @Test
    fun `a setback with nothing built changes nothing`() {
        val ramp = SpeedRamp()
        repeat(4) {
            ramp.next(floor, top, rate, 0)
            ramp.setBack(floor, 40.0, it * 100L)
            ramp.reset()
        }
        build(ramp, 500)
        assertEquals(top, ramp.speed, 1e-9)
    }

    @Test
    fun `a new flight forgets what the setbacks taught`() {
        val ramp = SpeedRamp()
        setbacks(ramp, 40.0, 0, 100, 200, 300)
        ramp.reset(forgetSetbacks = true)
        build(ramp, 400)
        assertEquals(top, ramp.speed, 1e-9)
    }
}
