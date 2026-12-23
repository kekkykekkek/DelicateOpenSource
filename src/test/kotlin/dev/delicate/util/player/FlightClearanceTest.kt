package dev.delicate.util.player

import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FlightClearanceTest {
    /** A gliding player's box (0.6 a side) with its feet at [x], [y], [z]. */
    private fun box(
        x: Double,
        y: Double,
        z: Double,
    ) = AABB(x - 0.3, y, z - 0.3, x + 0.3, y + 0.6, z + 0.3)

    /** Cells from a set of solid and liquid blocks; everything else is air. */
    private class World : FlightClearance.Cells {
        val cells = HashMap<Triple<Int, Int, Int>, Int>()

        fun fill(
            x: IntRange,
            y: IntRange,
            z: IntRange,
            what: Int,
        ) {
            for (a in x) for (b in y) for (c in z) cells[Triple(a, b, c)] = what
        }

        override fun at(
            x: Int,
            y: Int,
            z: Int,
        ) = cells[Triple(x, y, z)] ?: 0
    }

    private val speed = 2.78
    private val vertical = 1.54

    /** North, level, at full speed. */
    private val north = Vec3(0.0, 0.0, -speed)

    @Test
    fun `a clear move comes back untouched`() {
        val clearance = FlightClearance()
        val move = Vec3(1.0, -0.5, -2.0)
        assertSame(move, clearance.steer(World(), box(0.5, 100.0, 0.5), move, speed, vertical, 40.0))
        assertEquals(false, clearance.turned)
    }

    @Test
    fun `a wall ahead turns the move to a clear one nearby`() {
        val world = World().apply { fill(-20..20, 80..120, -12..-11, FlightClearance.SOLID) }
        val clearance = FlightClearance()
        val start = box(0.5, 100.0, 0.5)
        val out = clearance.steer(world, start, north, speed, vertical, 30.0)
        assertTrue(clearance.turned)
        // Clear for the same stretch of ticks it was asked about.
        assertTrue(FlightClearance.clear(world, start, out.scale(30.0 / speed)), "not clear: $out")
        // Still going roughly the way it wanted, not back.
        assertTrue(out.dot(north) > 0.0, "turned back: $out")
    }

    @Test
    fun `a thin pillar between two ticks of the move is still seen`() {
        // One block wide, 4 blocks out: a tick-by-tick check at 2.78 a tick jumps over it.
        val world = World().apply { fill(0..0, 90..110, -4..-4, FlightClearance.SOLID) }
        val clearance = FlightClearance()
        val start = box(0.5, 100.0, 0.5)
        val out = clearance.steer(world, start, north, speed, vertical, 10.0)
        assertTrue(clearance.turned)
        assertTrue(FlightClearance.clear(world, start, out.scale(10.0 / out.length())))
    }

    @Test
    fun `it will not dive into water, and keeps the margin over it`() {
        // Water 4 blocks under our feet, everywhere around.
        val world = World().apply { fill(-40..40, 90..95, -40..40, FlightClearance.LIQUID) }
        val clearance = FlightClearance()
        val start = box(0.5, 100.0, 0.5)
        val dive = Vec3(0.0, -vertical, -2.0)
        val out = clearance.steer(world, start, dive, speed, vertical, 20.0)
        assertTrue(clearance.turned)
        // Flying it for the whole stretch stays the margin above the surface (96).
        assertTrue(FlightClearance.clear(world, start, out.scale(20.0 / out.length()), liquidMargin = FlightClearance.LIQUID_MARGIN))
        assertTrue(out.y >= -1.0e-9, "still sinking toward the water: $out")
    }

    @Test
    fun `a strike only has to stay out of the water`() {
        val world = World().apply { fill(-40..40, 90..95, -40..40, FlightClearance.LIQUID) }
        val start = box(0.5, 99.0, 0.5)
        // Two ticks of a gentle dive end a block over the surface: fine for a strike, not for cruising.
        val dive = Vec3(0.0, -0.5, -2.0)
        assertSame(dive, FlightClearance().steer(world, start, dive, speed, vertical, 4.1, liquidMargin = 0.0))
        val cruising = FlightClearance()
        cruising.steer(world, start, dive, speed, vertical, 4.1)
        assertTrue(cruising.turned)
    }

    @Test
    fun `with liquids open a dive over water or lava is left alone`() {
        for (liquid in listOf("water", "lava")) {
            // A lake (or lava) 4 blocks under our feet: the chase passes NO_LIQUID, and nothing pushes it up or round.
            val world = World().apply { fill(-40..40, 90..95, -40..40, FlightClearance.LIQUID) }
            val clearance = FlightClearance()
            val dive = Vec3(0.0, -vertical, -2.0)
            assertSame(dive, clearance.steer(world, box(0.5, 100.0, 0.5), dive, speed, vertical, 20.0, FlightClearance.NO_LIQUID), liquid)
            assertFalse(clearance.turned, liquid)
        }
    }

    @Test
    fun `already low over water it can still fly level`() {
        // Feet a block over the surface (96): inside the margin, so only moves that sink further count against it.
        val world = World().apply { fill(-40..40, 90..95, -40..40, FlightClearance.LIQUID) }
        val clearance = FlightClearance()
        assertSame(north, clearance.steer(world, box(0.5, 97.0, 0.5), north, speed, vertical, 20.0))
    }

    @Test
    fun `boxed in on every side it stops rather than ram`() {
        val world =
            World().apply {
                fill(-2..2, 98..98, -2..2, FlightClearance.SOLID)
                fill(-2..2, 102..102, -2..2, FlightClearance.SOLID)
                fill(-2..-2, 99..101, -2..2, FlightClearance.SOLID)
                fill(2..2, 99..101, -2..2, FlightClearance.SOLID)
                fill(-1..1, 99..101, -2..-2, FlightClearance.SOLID)
                fill(-1..1, 99..101, 2..2, FlightClearance.SOLID)
            }
        val out = FlightClearance().steer(world, box(0.5, 99.5, 0.5), north, speed, vertical, 10.0)
        assertEquals(Vec3.ZERO, out)
    }

    @Test
    fun `a turn keeps to its side round a wall`() {
        // Its right end (east) is nearer: the turn goes right.
        val nearRight = World().apply { fill(-30..12, 80..120, -10..-9, FlightClearance.SOLID) }
        // Now the left end is nearer: a fresh look turns left, but one that has just turned right keeps to it.
        val nearLeft = World().apply { fill(-6..13, 80..120, -10..-9, FlightClearance.SOLID) }
        val start = box(0.5, 100.0, 0.5)
        val fresh = FlightClearance().steer(nearLeft, start, north, speed, vertical, 20.0)
        assertTrue(fresh.x < 0.0, "a fresh look should turn left here: $fresh")
        val kept = FlightClearance()
        val first = kept.steer(nearRight, start, north, speed, vertical, 20.0)
        assertTrue(first.x > 0.0, "should turn right first: $first")
        val second = kept.steer(nearLeft, start, north, speed, vertical, 20.0)
        assertTrue(second.x > 0.0, "flipped to the left: $second")
    }

    @Test
    fun `a dive at the ground pulls up and keeps its speed across`() {
        // Solid ground 4 under our feet: the dive would hit it; level flight would not.
        val world = World().apply { fill(-60..60, 90..95, -60..60, FlightClearance.SOLID) }
        val clearance = FlightClearance()
        val dive = Vec3(0.0, -1.2, -2.5)
        val out = clearance.steer(world, box(0.5, 100.0, 0.5), dive, speed, vertical, 20.0)
        assertTrue(clearance.turned)
        assertEquals(vertical, out.y, 1e-9)
        assertEquals(dive.x, out.x, 1e-9)
        assertEquals(dive.z, out.z, 1e-9)
    }

    @Test
    fun `with pullUpTicks a dive at the ground far below goes on down rather than climbing`() {
        // A steep dive at ground 30 blocks down. Without pullUpTicks it climbs away at once; with it, it keeps going
        // down until the ground is near.
        val world = World().apply { fill(-60..60, 60..69, -60..60, FlightClearance.SOLID) }
        val dive = Vec3(0.0, -vertical, -0.6)
        val start = box(0.5, 100.0, 0.5)
        val early = FlightClearance().steer(world, start, dive, speed, vertical, 40.0)
        assertEquals(vertical, early.y, 1e-9)
        val late = FlightClearance().steer(world, start, dive, speed, vertical, 40.0, pullUpTicks = 3.0)
        assertTrue(late.y < 0.0, "climbed with the ground 30 down: $late")
    }

    @Test
    fun `with pullUpTicks a dive just over the ground still pulls up`() {
        // The ground 2 under our feet: under a tick and a half of this dive away.
        val world = World().apply { fill(-60..60, 90..97, -60..60, FlightClearance.SOLID) }
        val clearance = FlightClearance()
        val dive = Vec3(0.0, -1.2, -2.5)
        val out = clearance.steer(world, box(0.5, 100.0, 0.5), dive, speed, vertical, 20.0, pullUpTicks = 3.0)
        assertEquals(vertical, out.y, 1e-9)
        assertEquals(dive.x, out.x, 1e-9)
        assertEquals(dive.z, out.z, 1e-9)
    }

    @Test
    fun `with passNarrow a dive at the ground still pulls up`() {
        val world = World().apply { fill(-60..60, 90..95, -60..60, FlightClearance.SOLID) }
        val clearance = FlightClearance()
        val dive = Vec3(0.0, -1.2, -2.5)
        val out = clearance.steer(world, box(0.5, 100.0, 0.5), dive, speed, vertical, 20.0, passNarrow = true)
        assertEquals(vertical, out.y, 1e-9)
        assertEquals(dive.x, out.x, 1e-9)
        assertEquals(dive.z, out.z, 1e-9)
    }

    @Test
    fun `a block floating in a dive's way pulls it up, or with passNarrow is passed beside`() {
        // One stone 4 ahead and 2 down, on the dive's way, with open air all round it.
        val world = World().apply { fill(0..0, 97..97, -4..-4, FlightClearance.SOLID) }
        val start = box(0.5, 100.0, 0.5)
        val dive = Vec3(0.0, -1.2, -2.5)
        assertEquals(vertical, FlightClearance().steer(world, start, dive, speed, vertical, 12.0).y, 1e-9)
        val clearance = FlightClearance()
        val out = clearance.steer(world, start, dive, speed, vertical, 12.0, passNarrow = true)
        assertTrue(clearance.turned)
        assertTrue(FlightClearance.clear(world, start, out.scale(12.0 / out.length())), "not clear: $out")
        // Nearly the dive it wanted: not a climb, and still on its way.
        assertTrue(out.y < 0.0, "pulled up: $out")
        assertTrue(out.normalize().dot(dive.normalize()) > 0.9, "turned far: $out")
    }

    @Test
    fun `a pair of blocks in a dive's way is narrow too, the edge of a wide one is not`() {
        val start = box(0.5, 100.0, 0.5)
        val dive = Vec3(0.0, -1.2, -2.5)
        val pair = World().apply { fill(0..1, 97..97, -4..-4, FlightClearance.SOLID) }
        assertTrue(FlightClearance().steer(pair, start, dive, speed, vertical, 12.0, passNarrow = true).y < 0.0)
        // A slab 9 wide across the way: no way past it either side, so it pulls up as over the ground.
        val slab = World().apply { fill(-4..4, 96..97, -6..-3, FlightClearance.SOLID) }
        assertEquals(vertical, FlightClearance().steer(slab, start, dive, speed, vertical, 12.0, passNarrow = true).y, 1e-9)
    }

    @Test
    fun `blocks floating close together are each still a stray, not a wall`() {
        // One in the dive's way and others 2 to either side of it: separate blocks with air between them.
        val world = World().apply {
            fill(0..0, 97..97, -4..-4, FlightClearance.SOLID)
            fill(2..2, 97..97, -4..-4, FlightClearance.SOLID)
            fill(-2..-2, 97..97, -4..-4, FlightClearance.SOLID)
        }
        val start = box(0.5, 100.0, 0.5)
        val dive = Vec3(0.0, -1.2, -2.5)
        val out = FlightClearance().steer(world, start, dive, speed, vertical, 12.0, passNarrow = true)
        assertTrue(out.y < vertical - 1e-9, "pulled up: $out")
        assertTrue(FlightClearance.clear(world, start, out.scale(12.0 / out.length())), "not clear: $out")
    }

    @Test
    fun `with passNarrow a dive at a wall beside a gap still pulls up`() {
        // A ridge under the way that ends a block and a half to the right of the dive: the edge of something wide, open
        // on one side only. Level flight clears it, as the pull-up needs.
        val world = World().apply { fill(-20..1, 96..97, -6..-3, FlightClearance.SOLID) }
        val start = box(0.5, 100.0, 0.5)
        val dive = Vec3(0.0, -1.2, -2.5)
        assertEquals(vertical, FlightClearance().steer(world, start, dive, speed, vertical, 12.0, passNarrow = true).y, 1e-9)
    }

    @Test
    fun `with keepHeading a block in the way is passed over or under, not turned from`() {
        // A stone 5 ahead at our height, a little to the right: the nearest way past is a turn, unless the heading is kept.
        val world = World().apply { fill(1..1, 100..100, -5..-5, FlightClearance.SOLID) }
        val start = box(0.5, 100.0, 0.5)
        val turned = FlightClearance().steer(world, start, north, speed, vertical, 8.0)
        assertTrue(turned.x != 0.0, "did not turn: $turned")
        val kept = FlightClearance().steer(world, start, north, speed, vertical, 8.0, keepHeading = true)
        assertEquals(north.x, kept.x, 1e-9)
        assertEquals(north.z, kept.z, 1e-9)
        assertTrue(kept.y != 0.0, "flew into it: $kept")
        assertTrue(FlightClearance.clear(world, start, kept.scale(8.0 / kept.length())), "not clear: $kept")
    }

    @Test
    fun `a glide that dives by itself turns round a hill below its height`() {
        // A hill 20 ahead whose top is 4 under our feet: level flight clears it, a dive at 0.48 a block meets it.
        val world = World().apply { fill(-8..8, 60..95, -28..-20, FlightClearance.SOLID) }
        val start = box(0.5, 100.0, 0.5)
        // Checked level, the hill is not in the way at all.
        val level = Vec3(0.0, 0.0, -1.0)
        assertSame(level, FlightClearance().steer(world, start, level, 1.0, 0.0, 30.0))
        val dive = Vec3(0.0, -0.48, -1.0)
        val clearance = FlightClearance()
        val out = clearance.steer(world, start, dive, 1.0, 0.0, 30.0, tilt = false)
        assertTrue(clearance.turned)
        // Same dive, same speed across: only the heading changed, and that way is clear.
        assertEquals(dive.y, out.y, 1e-9)
        assertEquals(1.0, sqrt(out.x * out.x + out.z * out.z), 1e-9)
        assertTrue(FlightClearance.clear(world, start, out.scale(30.0 / out.length())), "not clear: $out")
    }

    @Test
    fun `skimming the water it still will not dip in`() {
        // Feet 0.3 over the surface (96): the enlarged box already reaches into the water.
        val world = World().apply { fill(-40..40, 90..95, -40..40, FlightClearance.LIQUID) }
        val dive = Vec3(0.0, -0.5, -2.0)
        val out = FlightClearance().steer(world, box(0.5, 96.3, 0.5), dive, speed, vertical, 20.0)
        assertTrue(out.y >= 0.0, "dived on in: $out")
    }

    @Test
    fun `a strike into the water itself is refused`() {
        // Feet 2 over the surface (96); the dive would be in the water within two ticks.
        val world = World().apply { fill(-40..40, 90..95, -40..40, FlightClearance.LIQUID) }
        val clearance = FlightClearance()
        val dive = Vec3(0.0, -1.5, -2.0)
        val out = clearance.steer(world, box(0.5, 98.0, 0.5), dive, speed, vertical, 6.0, liquidMargin = 0.0)
        assertTrue(clearance.turned)
        assertTrue(FlightClearance.clear(world, box(0.5, 98.0, 0.5), out.scale(6.0 / dive.length()), liquidMargin = 0.0))
    }

    @Test
    fun `this tick's step is judged the way the game moves the box`() {
        // A block beside the corner of the step: the straight line to (2, 0, -2.5) misses it, but the game moves along
        // z first and then x, which runs into it.
        val world = World().apply { fill(0..0, 100..100, -3..-3, FlightClearance.SOLID) }
        val start = box(0.5, 100.0, 0.5)
        val step = Vec3(2.0, 0.0, -2.5)
        assertTrue(FlightClearance.clear(world, start, step, margin = 0.0))
        assertFalse(FlightClearance.stepClear(world, start, step))
        val clearance = FlightClearance()
        val out = clearance.steer(world, start, step, speed, vertical, 3.3)
        assertTrue(FlightClearance.stepClear(world, start, out), "the step it chose runs into the block: $out")
    }

    @Test
    fun `along a long tunnel that bends far ahead it keeps going`() {
        // 3x3 inside, straight north for 40 blocks, then shut: nothing turned fits, the move itself is clear 14 ticks.
        val world =
            World().apply {
                fill(-2..2, 98..102, -45..2, FlightClearance.SOLID)
                fill(-1..1, 99..101, -40..2, 0)
            }
        val clearance = FlightClearance()
        val start = box(0.5, 99.7, 0.5)
        val began = System.nanoTime()
        val out = clearance.steer(world, start, north, speed, vertical, 80.0)
        val ms = (System.nanoTime() - began) / 1.0e6
        println("tunnel: %.3f ms".format(ms))
        assertSame(north, out)
        assertTrue(clearance.blockedAhead)
        assertEquals(false, clearance.turned)
    }

    @Test
    fun `a dense pillar field costs well under a tick`() {
        // 2x2 pillars every 4 blocks, 60 tall, all round: most moves are blocked, so most calls search.
        val world = World()
        for (x in -40..40 step 4) {
            for (z in -40..40 step 4) {
                if (x == 0 && z == 0) continue
                world.fill(x..x + 1, 70..130, z..z + 1, FlightClearance.SOLID)
            }
        }
        val clearance = FlightClearance()
        val start = box(-1.5, 100.0, -1.5)
        var turned = 0
        val calls = 2000
        val began = System.nanoTime()
        for (i in 0 until calls) {
            val yaw = Math.toRadians(i * 7.0)
            val move = Vec3(-Math.sin(yaw) * speed, ((i % 5) - 2) * 0.5, Math.cos(yaw) * speed)
            clearance.steer(world, start, move, speed, vertical, 30.0)
            if (clearance.turned) turned++
        }
        val each = (System.nanoTime() - began) / 1.0e6 / calls
        println("pillar field: %.3f ms a call, %d of %d turned".format(each, turned, calls))
        assertTrue(each < 5.0, "$each ms a call")
    }
}
