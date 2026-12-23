package dev.delicate.util.player

import dev.delicate.util.entity.ProjectileThreat
import dev.delicate.util.player.DodgePlanner.Danger
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DodgePlannerTest {
    private val me = AABB(-0.3, 199.7, -0.3, 0.3, 200.3, 0.3)
    private val control = DodgePlanner.Response(1.4, 0.5, 1.0, 0, null, 0.0, false)

    private fun shot(
        from: Vec3,
        to: Vec3 = Vec3(0.0, 200.0, 0.0),
        speed: Double = 2.0,
    ) = along(from, to.subtract(from).normalize().scale(speed))

    private fun along(
        from: Vec3,
        motion: Vec3,
        own: Boolean = false,
    ) = DodgePlanner.Threat(ProjectileThreat.path(from, motion, 0.0, 20) { _, _ -> false }, own)

    private fun clearOf(
        move: Vec3,
        paths: List<DodgePlanner.Threat>,
    ) = paths.all { ProjectileThreat.gap(it.path, me, { k -> move.scale(k.toDouble()) }, it.own) >= DodgePlanner.SAFE_GAP }

    private fun dodge(
        paths: List<DodgePlanner.Threat>,
        r: DodgePlanner.Response = control,
        floor: Double = -64.0,
        ceiling: Double = 476.0,
        safe: (Vec3) -> Boolean = { true },
        planner: DodgePlanner = DodgePlanner(),
    ) = planner.dodge(me, Vec3.ZERO, Vec3.ZERO, paths, r, floor, ceiling, safe)

    @Test
    fun `one arrow is dodged off its line at full speed`() {
        val paths = listOf(shot(Vec3(0.0, 200.0, -20.0)))
        val move = dodge(paths)!!
        assertTrue(clearOf(move, paths))
        assertEquals(1.4, hypot(move.x, move.z), 1e-9)
    }

    @Test
    fun `a volley from three sides gets a way clear of every path`() {
        val volley = listOf(shot(Vec3(20.0, 200.0, 0.0)), shot(Vec3(0.0, 200.0, -20.0)), shot(Vec3(-14.1, 200.0, 14.1)))
        assertTrue(clearOf(dodge(volley)!!, volley))
    }

    @Test
    fun `a wall on the leaning side sends it the other way`() {
        // We lean +x.
        val paths = listOf(along(Vec3(-0.2, 200.0, -20.0), Vec3(0.0, 0.0, 2.0)))
        val move = dodge(paths, safe = { it.x < 0.5 })!!
        assertTrue(move.x < 0.0)
        assertTrue(clearOf(move, paths))
    }

    @Test
    fun `with no clear side it holds course rather than touch a block`() {
        assertNull(dodge(listOf(shot(Vec3(0.0, 200.0, -20.0))), safe = { false }))
    }

    @Test
    fun `an up dodge never plans past the ceiling`() {
        val paths = listOf(shot(Vec3(0.0, 200.0, -20.0)))
        val walls = { d: Vec3 -> abs(d.x) < 0.5 && abs(d.z) < 0.5 }
        assertTrue(dodge(paths, ceiling = 201.0, safe = walls)!!.y < 0.0)
        assertNull(dodge(paths, floor = 199.5, ceiling = 201.0, safe = walls))
    }

    @Test
    fun `the dodge never steps into a second arrow's path`() {
        // Leaning +x, where the second one sweeps.
        val first = along(Vec3(-0.2, 200.0, -10.0), Vec3(0.0, 0.0, 2.0))
        val second = along(Vec3(20.0, 200.0, 0.0), Vec3(-2.0, 0.0, 0.0))
        assertTrue(clearOf(dodge(listOf(first, second))!!, listOf(first, second)))
    }

    @Test
    fun `under lag a dodge too late to clear is not taken`() {
        val close = listOf(shot(Vec3(0.0, 200.0, -6.0)))
        assertNull(dodge(close, DodgePlanner.Response(1.4, 0.5, 1.0, 3, null, 0.0, false)))
        assertNotNull(dodge(close))
    }

    @Test
    fun `it keeps to the side it took while that side stays clear`() {
        val planner = DodgePlanner()
        val a = dodge(listOf(shot(Vec3(0.0, 200.0, -20.0))), planner = planner)!!
        val b = dodge(listOf(shot(Vec3(0.0, 200.0, -18.0))), planner = planner)!!
        assertTrue(Math.toDegrees(acos(a.normalize().dot(b.normalize()))) < DodgePlanner.KEEP_DEGREES)
    }

    @Test
    fun `a glide only turns, its climb and speed are its own`() {
        val glide = DodgePlanner.Response(1.5, 0.0, DodgePlanner.GLIDE_BLEND, 1, 45.0, 0.0, true)
        val ours = Vec3(0.0, -0.1, 1.5)
        // Crosses our gliding course at z 12 on tick 8, at the height we will have sunk to.
        val threat = along(Vec3(15.5, 199.2, 12.0), Vec3(-2.0, 0.0, 0.0))
        val move = DodgePlanner().dodge(me, ours, ours, listOf(threat), glide, -64.0, 476.0) { true }!!
        assertEquals(-0.1, move.y, 1e-9)
        assertEquals(1.5, hypot(move.x, move.z), 1e-9)
    }

    @Test
    fun `each ElytraFly mode gets its own response`() {
        val c = DodgePlanner.responseFor("Control", false, 1.4 to 0.5, 0.0, 0.0, 0)!!
        assertEquals(1.0, c.blend)
        assertEquals(0, c.lag)
        assertNull(c.turnStep)
        assertEquals(3, DodgePlanner.responseFor("Packet", false, 1.4 to 0.5, 0.0, 0.0, 3)!!.lag)
        assertEquals(1, DodgePlanner.responseFor("Grim", true, 1.4 to 0.5, 0.0, 0.0, 0)!!.lag)
        assertEquals(7, DodgePlanner.responseFor("Grim", false, 1.4 to 0.5, 0.0, 0.0, 2)!!.lag)
        assertEquals(DodgePlanner.GLIDE_BLEND, DodgePlanner.responseFor("Firework", false, 1.5 to 0.0, 1.5, 0.0, 0)!!.blend)
        assertEquals(DodgePlanner.ROCKET_BLEND, DodgePlanner.responseFor("Firework", true, 1.5 to 0.0, 1.5, 0.0, 0)!!.blend)
        assertTrue(DodgePlanner.responseFor("Pitch40", false, 1.0 to 0.0, 1.0, 0.0, 0)!!.glide)
        assertNull(DodgePlanner.responseFor("Bounce", false, 1.0 to 0.0, 1.0, 0.0, 0))
    }

    @Test
    fun `our own fresh shot is no threat, a stranger's from the same place is`() {
        val p = DodgePlanner()
        assertEquals(Danger.CLEAR, p.danger(me, Vec3.ZERO, listOf(along(Vec3(0.0, 200.0, 0.0), Vec3(3.0, 0.0, 0.0), own = true))))
        assertEquals(Danger.HIT, p.danger(me, Vec3.ZERO, listOf(along(Vec3(0.0, 200.0, 0.0), Vec3(3.0, 0.0, 0.0)))))
    }

    @Test
    fun `danger is HIT on a hit course, NEAR inside the safe gap, CLEAR beyond`() {
        val p = DodgePlanner()
        assertEquals(Danger.HIT, p.danger(me, Vec3.ZERO, listOf(shot(Vec3(0.0, 200.0, -20.0)))))
        assertEquals(Danger.NEAR, p.danger(me, Vec3.ZERO, listOf(along(Vec3(0.8, 200.0, -20.0), Vec3(0.0, 0.0, 2.0)))))
        assertEquals(Danger.CLEAR, p.danger(me, Vec3.ZERO, listOf(along(Vec3(3.0, 200.0, -20.0), Vec3(0.0, 0.0, 2.0)))))
    }
}
