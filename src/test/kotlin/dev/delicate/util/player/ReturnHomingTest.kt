package dev.delicate.util.player

import dev.delicate.util.player.ReturnHoming.Step
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals

class ReturnHomingTest {
    private val spot = Vec3(0.5, 200.0, 0.5)

    @Test
    fun `there once within Arrive and settled, one still move first`() {
        val h = ReturnHoming().apply { start() }
        assertEquals(Step.ON_WAY, h.step(spot, spot.add(3.0, 0.0, 0.0), 0.2, false, true, true))
        assertEquals(Step.STOP, h.step(spot, spot.add(0.1, 0.0, 0.0), 0.2, false, true, true))
        assertEquals(Step.ARRIVED, h.step(spot, spot.add(0.1, 0.0, 0.0), 0.2, false, true, true))
    }

    @Test
    fun `not there until it has settled`() {
        val h = ReturnHoming().apply { start() }
        assertEquals(Step.ON_WAY, h.step(spot, spot.add(0.1, 0.0, 0.0), 1.5, false, true, false))
    }

    @Test
    fun `gives up after GIVE_UP_TICKS without a block nearer, never while it cannot steer`() {
        val h = ReturnHoming().apply { start() }
        val stuck = spot.add(10.0, 0.0, 0.0)
        repeat(ReturnHoming.GIVE_UP_TICKS + 1) { assertEquals(Step.ON_WAY, h.step(spot, stuck, 0.2, false, false, true)) }
        repeat(ReturnHoming.GIVE_UP_TICKS) { assertEquals(Step.ON_WAY, h.step(spot, stuck, 0.2, false, true, true)) }
        assertEquals(Step.GAVE_UP, h.step(spot, stuck, 0.2, false, true, true))
    }

    @Test
    fun `a level return counts distance across only`() {
        val h = ReturnHoming().apply { start() }
        assertEquals(Step.STOP, h.step(spot, spot.add(0.1, 5.0, 0.0), 0.2, true, true, true))
    }
}
