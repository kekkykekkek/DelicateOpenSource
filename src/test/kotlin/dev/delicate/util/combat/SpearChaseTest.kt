package dev.delicate.util.combat

import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpearChaseTest {
    private val chase = SpearChase()
    private val fleeing = Vec3(0.0, 0.0, 2.85)

    @Test
    fun `a strike from over and behind closes far faster than flying down the line`() {
        val line = Vec3(0.0, -1.0, 1.0).normalize()
        val move = chase.strikeMove(line, fleeing, 3.0, 1.54)
        // Full speed across and full speed down at once, both within the glide's top speeds.
        assertEquals(3.0, sqrt(move.x * move.x + move.z * move.z), 1.0e-9)
        assertEquals(-1.54, move.y, 1.0e-9)
        // About 1.2 blocks a tick along the look, where a move straight down the line closes about 0.2.
        assertTrue(move.subtract(fleeing).dot(line) > 1.1)
    }

    @Test
    fun `straight over it the strike keeps with it across and dives at full speed`() {
        val move = chase.strikeMove(Vec3(0.0, -1.0, 0.0), fleeing, 3.0, 1.54)
        assertEquals(0.0, move.x, 1.0e-9)
        assertEquals(2.85, move.z, 1.0e-9)
        assertEquals(-1.54, move.y, 1.0e-9)
    }

    @Test
    fun `level behind it the strike stays level and only out-paces it`() {
        val move = chase.strikeMove(Vec3(0.0, 0.0, 1.0), fleeing, 3.0, 1.54)
        assertTrue(abs(move.y) < 1.0e-9)
        assertEquals(0.15, move.subtract(fleeing).dot(Vec3(0.0, 0.0, 1.0)), 1.0e-9)
    }

    @Test
    fun `passing it this tick keeps the yaw where it is now rather than turning back`() {
        // 2.5 ahead and flying 3 a tick at it: next tick it is behind us, so the next tick's yaw looks back the other way.
        val look = chase.keptLook(Vec3.ZERO, Vec3(0.0, 0.0, 2.5), Vec3.ZERO, Vec3(0.0, 0.0, 3.0), Vec3(0.0, 0.0, 5.5))
        assertNotNull(look)
        // Looking at it as it is this tick: the contact the last tick's ray makes counts at the run's full speed.
        assertEquals(3.0, look.dot(Vec3(0.0, 0.0, 3.0)), 1.0e-9)
    }

    @Test
    fun `a run still short of it keeps the usual aim`() {
        assertNull(chase.keptLook(Vec3.ZERO, Vec3(0.0, 0.0, 6.0), Vec3.ZERO, Vec3(0.0, 0.0, 1.0), Vec3(0.0, 0.0, 7.0)))
        // Out of the charge's reach this tick, nothing can count: the usual aim too.
        assertNull(chase.keptLook(Vec3.ZERO, Vec3(0.0, 0.0, 12.0), Vec3.ZERO, Vec3(0.0, 0.0, 3.0), Vec3(0.0, 0.0, 15.0)))
    }

    @Test
    fun `crossing over it the look stays on it and closes along this tick's line`() {
        // Over and beside one flying north: the strike goes across and down past it within the tick.
        val drift = Vec3(0.0, 0.0, 3.0)
        val there = Vec3(1.5, -2.5, 0.0)
        val move = Vec3(2.5, -1.54, 3.0)
        val look = chase.keptLook(Vec3.ZERO, there, drift, move, there)
        assertNotNull(look)
        assertTrue(look.dot(move.subtract(drift)) > 1.0)
    }
}
