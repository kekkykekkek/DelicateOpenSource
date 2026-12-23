package dev.delicate.util.entity

import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProjectileThreatTest {
    private val box = AABB(-0.3, 99.7, -0.3, 0.3, 100.3, 0.3)

    private fun straight(
        from: Vec3,
        motion: Vec3,
    ) = ProjectileThreat.path(from, motion, 0.0, 20) { _, _ -> false }

    @Test
    fun `an arrow straight at a still box hits on the step that reaches it`() {
        // Drag slows it: step 10 runs from z -0.88 to z 0.93, through the box.
        assertEquals(10, ProjectileThreat.hitTick(straight(Vec3(0.0, 100.0, -20.0), Vec3(0.0, 0.0, 2.0)), box))
    }

    @Test
    fun `a box flying across the line is missed, one flying into it is hit`() {
        val across = { k: Int -> Vec3(1.4 * k, 0.0, 0.0) }
        assertNull(ProjectileThreat.hitTick(straight(Vec3(0.0, 100.0, -20.0), Vec3(0.0, 0.0, 2.0)), box, across))
        assertEquals(10, ProjectileThreat.hitTick(straight(Vec3(14.0, 100.0, -20.0), Vec3(0.0, 0.0, 2.0)), box, across))
    }

    @Test
    fun `a step meets the box swept across its tick`() {
        // The box moves 1.4 across this tick and the shot runs through where it ends up: both are in that space at once.
        val path = listOf(Vec3(1.4, 100.0, -0.5), Vec3(1.4, 100.0, 1.5))
        val across = { k: Int -> Vec3(1.4 * k, 0.0, 0.0) }
        assertEquals(0, ProjectileThreat.hitTick(path, box, across))
        assertEquals(0.0, ProjectileThreat.gap(path, box, across), 1e-9)
    }

    @Test
    fun `the step that meets a block still counts, nothing after it`() {
        val path = ProjectileThreat.path(Vec3(0.0, 100.0, -20.0), Vec3(0.0, 0.0, 2.0), 0.0, 20) { _, to -> to.z > -5.0 }
        assertTrue(path.last().z > -5.0)
        assertTrue(path[path.size - 2].z <= -5.0)
        assertNull(ProjectileThreat.hitTick(path, box))
    }

    @Test
    fun `drag and gravity bend the path`() {
        val p = ProjectileThreat.path(Vec3.ZERO, Vec3(1.0, 0.0, 0.0), 0.05, 3) { _, _ -> false }
        assertEquals(1.99, p[2].x, 1e-9)
        assertEquals(-0.05, p[2].y, 1e-9)
    }

    @Test
    fun `our own arrow cannot hit us before it has left our box`() {
        val out = straight(Vec3(0.0, 100.0, 0.0), Vec3(0.0, 0.0, 3.0))
        assertEquals(0, ProjectileThreat.hitTick(out, box))
        assertNull(ProjectileThreat.hitTick(out, box, own = true))
        assertEquals(0.0, ProjectileThreat.gap(out, box), 1e-9)
        assertTrue(ProjectileThreat.gap(out, box, own = true) > 2.0)
        val back = listOf(Vec3(0.0, 100.0, 0.0), Vec3(0.0, 100.0, 3.0), Vec3(0.0, 100.0, 0.0))
        assertEquals(1, ProjectileThreat.hitTick(back, box, own = true))
    }

    @Test
    fun `Ignore Own and Ignore Friends leave those shots alone`() {
        assertFalse(ProjectileThreat.watched(arrow = true, own = true, friend = false, all = false, ignoreOwn = true, ignoreFriends = true))
        assertTrue(ProjectileThreat.watched(arrow = true, own = true, friend = false, all = false, ignoreOwn = false, ignoreFriends = true))
        assertFalse(ProjectileThreat.watched(arrow = true, own = false, friend = true, all = false, ignoreOwn = true, ignoreFriends = true))
        assertTrue(ProjectileThreat.watched(arrow = true, own = false, friend = true, all = false, ignoreOwn = true, ignoreFriends = false))
        assertFalse(ProjectileThreat.watched(arrow = false, own = false, friend = false, all = false, ignoreOwn = true, ignoreFriends = true))
        assertTrue(ProjectileThreat.watched(arrow = false, own = false, friend = false, all = true, ignoreOwn = true, ignoreFriends = true))
    }

    @Test
    fun `the gap is the least distance between the path and the box`() {
        val past = straight(Vec3(2.3, 100.0, -20.0), Vec3(0.0, 0.0, 2.0))
        assertEquals(2.0, ProjectileThreat.gap(past, box), 1e-9)
        assertNull(ProjectileThreat.hitTick(past, box))
    }
}
