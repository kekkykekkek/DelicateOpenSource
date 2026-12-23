package dev.delicate.util.combat

import dev.delicate.util.player.FlightClearance
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroundDiveTest {
    /** Cells from a set of solid blocks; everything else is air. */
    private class World : FlightClearance.Cells {
        val cells = HashMap<Triple<Int, Int, Int>, Int>()

        fun fill(
            x: IntRange,
            y: IntRange,
            z: IntRange,
            what: Int = FlightClearance.SOLID,
        ) = apply { for (a in x) for (b in y) for (c in z) cells[Triple(a, b, c)] = what }

        fun clear(
            x: IntRange,
            y: IntRange,
            z: IntRange,
        ) = apply { for (a in x) for (b in y) for (c in z) cells.remove(Triple(a, b, c)) }

        override fun at(
            x: Int,
            y: Int,
            z: Int,
        ) = cells[Triple(x, y, z)] ?: 0
    }

    /** Flat ground: its top at y 100, under everything the tests reach. */
    private fun ground() = World().fill(-30..30, 99..99, -30..30)

    /** A standing player's feet at the middle of block (0, 100, 0), and its middle. */
    private val feet = Vec3(0.5, 100.0, 0.5)
    private val mid = feet.add(0.0, 0.9, 0.0)

    /** Where the eyes start a dive [distance] out from [at], [angle] degrees down, from the way [yaw] degrees out (0 south). */
    private fun eye(
        angle: Double,
        yaw: Double = 0.0,
        at: Vec3 = mid,
        distance: Double = 10.0,
    ): Vec3 {
        val down = Math.toRadians(angle)
        val out = Math.toRadians(yaw)
        return Vec3(at.x - sin(out) * cos(down) * distance, at.y + sin(down) * distance, at.z + cos(out) * cos(down) * distance)
    }

    /** A gliding box's dive (0.6 a side, eyes 0.4 over its feet) to 2 short of [at], the last [closeIn] of it close. */
    private fun dive(
        world: World,
        from: Vec3,
        closeIn: Double = 4.0,
        at: Vec3 = mid,
    ) = GroundDive.clearDive(world, from, at, 2.0, closeIn, 0.6, 0.6, 0.4)

    @Test
    fun `standing on the ground, hopping over it, and in the air`() {
        val world = ground()
        assertTrue(GroundDive.standsOnGround(world, feet, 0.6))
        assertTrue(GroundDive.standsOnGround(world, feet.add(0.0, 1.0, 0.0), 0.6))
        assertFalse(GroundDive.standsOnGround(world, feet.add(0.0, 2.0, 0.0), 0.6))
        assertFalse(GroundDive.standsOnGround(World(), feet, 0.6))
    }

    @Test
    fun `a roof or leaves over the head cover it, a tree beside it does not`() {
        assertTrue(GroundDive.covered(ground().fill(-4..4, 103..103, -4..4), feet, 0.6, 1.8))
        assertTrue(GroundDive.covered(ground().fill(0..0, 104..105, 0..0), feet, 0.6, 1.8))
        assertFalse(GroundDive.covered(ground().fill(1..5, 101..104, -2..2), feet, 0.6, 1.8))
        assertFalse(GroundDive.covered(ground(), feet, 0.6, 1.8))
    }

    @Test
    fun `on open ground a dive is clear from every side`() {
        val world = ground()
        for (yaw in listOf(0.0, 90.0, 180.0, 270.0)) assertTrue(dive(world, eye(29.0, yaw)), "from $yaw")
    }

    @Test
    fun `into a pit only a steep dive reaches down`() {
        // A 3x3 pit 2 deep round the target, which stands on its floor.
        val world = World().fill(-30..30, 97..99, -30..30).clear(-1..1, 98..99, -1..1)
        val inPit = Vec3(0.5, 98.9, 0.5)
        assertFalse(dive(world, eye(29.0, at = inPit), at = inPit))
        assertTrue(dive(world, eye(59.0, at = inPit), at = inPit))
    }

    @Test
    fun `under a roof no dive from above gets in`() {
        // A roof 1.2 over its head, 4.5 out on every side: only a level run slips in under it.
        val world = ground().fill(-4..4, 103..103, -4..4)
        for (angle in listOf(29.0, 45.0, 60.0, 80.0)) assertFalse(dive(world, eye(angle)), "at $angle")
    }

    @Test
    fun `against a wall only the open side has a dive`() {
        // A wall 8 high right behind the target, north of it.
        val world = ground().fill(-8..8, 100..107, -2..-1)
        assertTrue(dive(world, eye(29.0, 0.0)))
        assertFalse(dive(world, eye(29.0, 180.0)))
    }

    @Test
    fun `a canopy beside the head only lets the last stretch pass close`() {
        // Leaves from 0.2 east of the target's box, from just over its head up, beside the way in from the south.
        val world = ground().fill(1..5, 102..104, -2..3)
        assertTrue(dive(world, eye(29.0)))
        assertFalse(dive(world, eye(29.0), closeIn = 0.0))
    }

    @Test
    fun `a wall screening our side leaves the flank open`() {
        // A wall 5 high 3 south of the target, across the way in from the south.
        val world = ground().fill(-3..3, 100..104, 3..3)
        assertFalse(dive(world, eye(29.0, 0.0)))
        assertTrue(dive(world, eye(29.0, 90.0)))
    }

    @Test
    fun `the last stretch passes close, the way there keeps the margin`() {
        // A post 0.3 off the line: too close for the full margin, room for the close one.
        val world = World().fill(1..1, 0..20, 6..6)
        val box = AABB(0.2, 10.0, 0.2, 0.8, 10.6, 0.8)
        assertTrue(GroundDive.clearRun(world, box, Vec3(0.0, 0.0, 8.0), 4.0))
        assertFalse(GroundDive.clearRun(world, box, Vec3(0.0, 0.0, 8.0), 1.0))
    }

    /** A run's start for a run 12 long at 0.3 up per block across, asked for from [side] (a level unit vector). */
    private fun runStart(
        world: World,
        side: Vec3,
        at: Vec3 = mid,
    ) = GroundDive.runStart(world, at, side, 0.3, 12.0, 2.0, 4.0, 0.6, 0.6, 0.4)

    @Test
    fun `on open ground a run starts out on our side at its slope`() {
        val start = runStart(ground(), Vec3(0.0, 0.0, 1.0))!!
        val across = 12.0 / sqrt(1.09)
        assertEquals(mid.x, start.x, 1.0e-9)
        assertEquals(mid.z + across, start.z, 1.0e-9)
        assertEquals(mid.y + 0.3 * across, start.y, 1.0e-9)
        assertEquals(12.0, start.distanceTo(mid), 1.0e-9)
        assertTrue(dive(ground(), start))
    }

    @Test
    fun `a wall screening our side moves the run to the nearest open side`() {
        // A wall 5 high 3 south of the target: the shallow run from the south meets it, from a flank it does not.
        val world = ground().fill(-3..3, 100..104, 3..3)
        val start = runStart(world, Vec3(0.0, 0.0, 1.0))!!
        val out = start.subtract(mid).multiply(1.0, 0.0, 1.0).normalize()
        assertTrue(out.z < 0.8, "turned off the south: $out")
        assertTrue(out.z > -0.8, "not round to the far side: $out")
        assertTrue(dive(world, start))
        assertFalse(dive(world, Vec3(mid.x, mid.y + 0.3 * 12.0 / sqrt(1.09), mid.z + 12.0 / sqrt(1.09))))
    }

    @Test
    fun `against a wall the run comes from the open side`() {
        // A wall 8 high right behind the target, north of it, and us north over it.
        val world = ground().fill(-8..8, 100..107, -2..-1)
        val start = runStart(world, Vec3(0.0, 0.0, -1.0))!!
        assertTrue(start.z > mid.z + 4.0, "from the south: $start")
    }

    @Test
    fun `down a pit no run comes in shallow`() {
        val world = World().fill(-30..30, 97..99, -30..30).clear(-1..1, 98..99, -1..1)
        assertNull(runStart(world, Vec3(0.0, 0.0, 1.0), Vec3(0.5, 98.9, 0.5)))
    }

    @Test
    fun `the ray stops at a block and passes over it`() {
        val world = ground().fill(0..0, 100..101, 3..3)
        assertFalse(GroundDive.rayClear(world, Vec3(0.5, 100.5, 6.5), Vec3(0.5, 100.5, 0.5)))
        assertTrue(GroundDive.rayClear(world, Vec3(0.5, 103.5, 6.5), Vec3(0.5, 102.5, 0.5)))
    }
}
