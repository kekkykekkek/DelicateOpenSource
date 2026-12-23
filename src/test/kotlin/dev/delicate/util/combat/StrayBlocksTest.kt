package dev.delicate.util.combat

import dev.delicate.util.player.FlightClearance
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StrayBlocksTest {
    /** Cells from a set of solid blocks; everything else is air. */
    private class World : FlightClearance.Cells {
        val cells = HashSet<Triple<Int, Int, Int>>()

        fun fill(
            x: IntRange,
            y: IntRange,
            z: IntRange,
        ) = apply { for (a in x) for (b in y) for (c in z) cells += Triple(a, b, c) }

        override fun at(
            x: Int,
            y: Int,
            z: Int,
        ) = if (Triple(x, y, z) in cells) FlightClearance.SOLID else 0
    }

    private fun narrow(
        world: World,
        from: Vec3,
        to: Vec3,
    ) = StrayBlocks.narrowInWay(from, to) { a, b -> GroundDive.rayClear(world, a, b) }

    /** Our eye, and a target's middle 16 north of it at the same height. */
    private val eye = Vec3(0.5, 100.5, 0.5)
    private val target = Vec3(0.5, 100.5, -15.5)

    @Test
    fun `one block floating on the line is narrow, wherever the line crosses it`() {
        for (dx in listOf(-0.45, 0.0, 0.45)) {
            for (dy in listOf(-0.45, 0.0, 0.45)) {
                val world = World().fill(0..0, 100..100, -8..-8)
                val from = eye.add(dx, dy, 0.0)
                val to = target.add(dx, dy, 0.0)
                assertFalse(GroundDive.rayClear(world, from, to))
                assertTrue(narrow(world, from, to), "line off by $dx, $dy")
            }
        }
    }

    @Test
    fun `a pair side by side or one over the other is narrow too`() {
        assertTrue(narrow(World().fill(0..1, 100..100, -8..-8), eye, target))
        assertTrue(narrow(World().fill(-1..0, 100..100, -8..-8), eye, target))
        assertTrue(narrow(World().fill(0..0, 100..101, -8..-8), eye, target))
    }

    @Test
    fun `a block on a diving line is narrow, the ground under the target is not in the way`() {
        // Diving onto a target on flat ground (its top at 100) from 8 up: a stray halfway, nothing beside it.
        val ground = World().fill(-20..20, 99..99, -30..10)
        val from = Vec3(0.5, 108.5, 0.5)
        val to = Vec3(0.5, 100.9, -10.5)
        assertTrue(narrow(ground.fill(0..0, 104..104, -5..-5), from, to))
    }

    @Test
    fun `a wall, a roof or the edge of a gap in a wall is not narrow`() {
        // A wall 9 wide and 9 tall across the way.
        assertFalse(narrow(World().fill(-4..4, 96..104, -8..-8), eye, target))
        // A roof over a target sitting under it, seen from above.
        val roof = World().fill(-6..6, 104..104, -21..-9)
        assertFalse(narrow(roof, Vec3(0.5, 112.5, 0.5), Vec3(0.5, 100.9, -15.5)))
        // A wall with a gap a block wide just beside the line: one line beside goes through the gap, the other into the wall.
        val gap = World().fill(-8..8, 90..110, -8..-8).apply { cells.removeIf { (x, y, _) -> x == 2 && y in 99..101 } }
        assertFalse(narrow(gap, eye, target))
    }

    @Test
    fun `a line straight down still has lines beside it`() {
        val world = World().fill(0..0, 105..105, 0..0)
        assertTrue(narrow(world, Vec3(0.5, 110.5, 0.5), Vec3(0.5, 100.5, 0.5)))
    }
}
