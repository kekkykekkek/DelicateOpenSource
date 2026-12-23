package dev.delicate.util.player

import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HoverHoldTest {
    @Test
    fun `the first tick it holds takes the spot and asks for no movement`() {
        val hold = HoverHold()
        assertEquals(Vec3.ZERO, hold.toward(Vec3(10.0, 200.0, -5.0), true, 2.0, 1.5))
    }

    @Test
    fun `below and beside the spot it heads back, half the way a tick, within the speeds`() {
        val hold = HoverHold()
        hold.toward(Vec3(0.0, 200.0, 0.0), true, 2.0, 1.5)
        val back = hold.toward(Vec3(0.4, 198.0, -0.2), true, 2.0, 1.5)!!
        assertEquals(-0.2, back.x, 1e-9)
        assertEquals(1.0, back.y, 1e-9)
        assertEquals(0.1, back.z, 1e-9)
        // Further off, it goes back at the speeds and no faster.
        val far = hold.toward(Vec3(6.0, 196.0, 0.0), true, 2.0, 1.5)!!
        assertEquals(2.0, sqrt(far.x * far.x + far.z * far.z), 1e-9)
        assertEquals(1.5, far.y, 1e-9)
    }

    @Test
    fun `farther off than a gap drifts it, it holds where it is instead of flying back`() {
        val hold = HoverHold()
        hold.toward(Vec3(0.0, 200.0, 0.0), true, 2.0, 1.5)
        assertEquals(Vec3.ZERO, hold.toward(Vec3(400.0, 150.0, 0.0), true, 2.0, 1.5))
        assertEquals(0.5, hold.toward(Vec3(400.0, 149.0, 0.0), true, 2.0, 1.5)!!.y, 1e-9)
    }

    @Test
    fun `a teleport forgets the spot`() {
        val hold = HoverHold()
        hold.toward(Vec3(0.0, 200.0, 0.0), true, 2.0, 1.5)
        hold.reset()
        assertEquals(Vec3.ZERO, hold.toward(Vec3(3.0, 198.0, 0.0), true, 2.0, 1.5))
    }

    @Test
    fun `input forgets the spot, and the next hover holds where it stops`() {
        val hold = HoverHold()
        hold.toward(Vec3(0.0, 200.0, 0.0), true, 2.0, 1.5)
        assertNull(hold.toward(Vec3(50.0, 230.0, 0.0), false, 2.0, 1.5))
        assertEquals(Vec3.ZERO, hold.toward(Vec3(50.0, 230.0, 0.0), true, 2.0, 1.5))
        assertEquals(-0.5, hold.toward(Vec3(50.0, 231.0, 0.0), true, 2.0, 1.5)!!.y, 1e-9)
    }
}
