package dev.delicate.util.player

import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FlightRouteTest {
    /** An empty grid [nx] x [ny] x [nz] at the origin. */
    private class Box(
        val nx: Int,
        val ny: Int,
        val nz: Int,
    ) {
        val cells = ByteArray(nx * ny * nz)

        fun fill(
            x: IntRange,
            y: IntRange,
            z: IntRange,
            what: Int,
        ) {
            for (a in x) for (b in y) for (c in z) cells[(b * nz + c) * nx + a] = what.toByte()
        }

        fun grid() = FlightRoute.Grid(0, 0, 0, nx, ny, nz, cells)
    }

    private fun boxAt(feet: Vec3) = AABB(feet.x - 0.3, feet.y, feet.z - 0.3, feet.x + 0.3, feet.y + 0.6, feet.z + 0.3)

    /** Every straight leg of [points] can be flown by a gliding box in [grid]. */
    private fun legsClear(
        grid: FlightRoute.Grid,
        points: List<Vec3>,
    ) = points.zipWithNext().all { (a, b) -> FlightClearance.clear(grid, boxAt(a), b.subtract(a), 0.0) }

    @Test
    fun `finds the one gap in a wall`() {
        // A wall straight across at z 20-21 with a 4x4 gap far to the side.
        val box = Box(40, 20, 40).apply { fill(0..39, 0..19, 20..21, FlightClearance.SOLID) }
        box.fill(30..33, 8..11, 20..21, 0)
        val plan = assertNotNull(FlightRoute.searchNow(box.grid(), Vec3(5.5, 9.2, 5.5), Vec3(5.5, 9.2, 35.5)))
        assertTrue(plan.reached)
        assertTrue(legsClear(box.grid(), plan.points), "a leg goes through the wall: ${plan.points}")
        assertTrue(plan.points.any { it.x in 29.0..35.0 && it.z in 15.0..26.0 }, "not through the gap: ${plan.points}")
        // Pulled tight: a handful of legs, not one per cell.
        assertTrue(plan.points.size <= 6, "${plan.points.size} points")
    }

    @Test
    fun `keeps out of water and the margin over it`() {
        // A pool filling the floor of the grid up to y 4: the margin closes y 5 and 6 over it.
        val box = Box(30, 20, 30).apply { fill(0..29, 0..4, 0..29, FlightClearance.LIQUID) }
        // A wall to go over or round, 10 tall from the water up.
        box.fill(0..29, 5..14, 14..15, FlightClearance.SOLID)
        val plan = assertNotNull(FlightRoute.searchNow(box.grid(), Vec3(15.5, 10.2, 3.5), Vec3(15.5, 10.2, 26.5)))
        assertTrue(plan.reached)
        assertTrue(plan.points.all { it.y >= 7.0 }, "too low over the water: ${plan.points}")
    }

    @Test
    fun `with liquids open a route goes low over a lake as over air`() {
        // The same pool and wall: the chase's routes treat the water as air, so the way round can run just over it.
        val box = Box(30, 20, 30).apply { fill(0..29, 0..4, 0..29, FlightClearance.LIQUID) }
        box.fill(0..29, 7..19, 14..15, FlightClearance.SOLID)
        val plan = assertNotNull(FlightRoute.searchNow(box.grid(), Vec3(15.5, 5.2, 3.5), Vec3(15.5, 5.2, 26.5), avoidLiquids = false))
        assertTrue(plan.reached)
        assertTrue(plan.points.all { it.y < 7.0 }, "kept off the water: ${plan.points}")
        // Kept off it, the wall leaves no way at all.
        assertFalse(assertNotNull(FlightRoute.searchNow(box.grid(), Vec3(15.5, 7.2, 3.5), Vec3(15.5, 5.2, 26.5))).reached)
    }

    @Test
    fun `a goal sealed in ends at the nearest reachable point`() {
        val box = Box(30, 20, 30).apply { fill(18..24, 6..12, 18..24, FlightClearance.SOLID) }
        box.fill(20..22, 8..10, 20..22, 0)
        val plan = assertNotNull(FlightRoute.searchNow(box.grid(), Vec3(3.5, 9.2, 3.5), Vec3(21.5, 9.2, 21.5)))
        assertFalse(plan.reached)
        assertTrue(plan.points.last().distanceTo(Vec3(21.5, 9.2, 21.5)) < 6.0, "ended at ${plan.points.last()}")
    }

    @Test
    fun `a full-size grid searches quickly`() {
        // 96x64x96 with a wall right across it and one gap well off to the side and below.
        val box = Box(96, 64, 96).apply { fill(0..95, 0..63, 48..49, FlightClearance.SOLID) }
        box.fill(60..63, 30..33, 48..49, 0)
        val started = System.nanoTime()
        val plan = assertNotNull(FlightRoute.searchNow(box.grid(), Vec3(4.5, 50.2, 4.5), Vec3(4.5, 50.2, 90.5)))
        val ms = (System.nanoTime() - started) / 1.0e6
        assertTrue(plan.reached)
        println("full-size search: %.1f ms, %d cells, %d points".format(ms, plan.expanded, plan.points.size))
        assertTrue(ms < 2000.0, "took $ms ms")
    }
}
