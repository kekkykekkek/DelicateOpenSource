package dev.delicate.util.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChestplateGlideTest {
    private val glide = ChestplateGlide()

    /** One tick of ElytraFly's rule: whether the chestplate flight is on after it. */
    private fun tick(
        armed: Boolean,
        ready: Boolean = true,
        takeoff: Boolean = false,
        onGround: Boolean = false,
    ) = glide.flightArmed(armed, ready, takeoff, onGround)

    @Test
    fun `a jump with a ready glide starts the flight, from the ground too`() {
        assertTrue(tick(armed = false, takeoff = true))
        assertTrue(tick(armed = false, takeoff = true, onGround = true))
    }

    @Test
    fun `a jump with no ready glide starts nothing`() {
        assertFalse(tick(armed = false, ready = false, takeoff = true))
    }

    @Test
    fun `one tick without a ready glide keeps the flight`() {
        assertTrue(tick(armed = true, ready = false))
        assertTrue(tick(armed = true))
    }

    @Test
    fun `a three tick gap keeps the flight on until the glide is back`() {
        var armed = true
        repeat(3) { armed = tick(armed, ready = false) }
        assertTrue(armed)
        assertTrue(tick(armed))
    }

    @Test
    fun `a second without a ready glide ends the flight`() {
        var armed = true
        repeat(19) { armed = tick(armed, ready = false) }
        assertTrue(armed)
        assertFalse(tick(armed, ready = false))
    }

    @Test
    fun `a ready tick starts the count again`() {
        var armed = true
        repeat(15) { armed = tick(armed, ready = false) }
        armed = tick(armed)
        repeat(15) { armed = tick(armed, ready = false) }
        assertTrue(armed)
    }

    @Test
    fun `landing ends the flight, ready or not`() {
        assertFalse(tick(armed = true, onGround = true))
        assertFalse(tick(armed = true, ready = false, onGround = true))
    }

    @Test
    fun `holding a flight needs no jump`() {
        var armed = tick(armed = false, takeoff = true)
        repeat(100) { armed = tick(armed) }
        assertTrue(armed)
    }
}
