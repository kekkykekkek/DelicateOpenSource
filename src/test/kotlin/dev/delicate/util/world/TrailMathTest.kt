package dev.delicate.util.world

import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrailMathTest {
    /** A map of chunk ages: new land, with old chunks laid over it. */
    private class Grid {
        val fresh = LongOpenHashSet()
        val old = LongOpenHashSet()

        fun newLand(
            xs: IntRange,
            zs: IntRange,
        ) {
            for (x in xs) for (z in zs) fresh.add(TrailMath.key(x, z))
        }

        fun oldChunk(
            x: Int,
            z: Int,
        ) {
            val key = TrailMath.key(x, z)
            fresh.remove(key)
            old.add(key)
        }

        fun find(minLength: Double = 16.0): TrailMath.Found = TrailMath.find(fresh, old, minLength, 0.5) { false }!!
    }

    private fun TrailMath.Found.end(
        x: Int,
        z: Int,
    ): TrailMath.End? = ends.firstOrNull { abs(it.x - x) <= TIP && abs(it.z - z) <= TIP }

    @Test
    fun `keys pack x high and z low, as NewChunks does`() {
        val key = TrailMath.key(-5, 7)
        assertEquals(-5L shl 32 or 7L, key)
        assertEquals(-5, TrailMath.x(key))
        assertEquals(7, TrailMath.z(key))
        val other = TrailMath.key(123_456, -654_321)
        assertEquals(123_456, TrailMath.x(other))
        assertEquals(-654_321, TrailMath.z(other))
    }

    @Test
    fun `a line running along x through new land has two closed ends at its tips`() {
        val grid = Grid()
        grid.newLand(-135..-45, -47..-27)
        for (x in -120..-60) grid.oldChunk(x, -37)

        val found = grid.find()
        assertEquals(2, found.ends.size, "ends: ${found.ends}")
        val west = assertNotNull(found.end(-120, -37), "no end at the west tip: ${found.ends}")
        val east = assertNotNull(found.end(-60, -37), "no end at the east tip: ${found.ends}")
        assertEquals(TrailMath.Kind.CLOSED, west.kind)
        assertEquals(TrailMath.Kind.CLOSED, east.kind)
        // Pointing out of the trail, along x only.
        assertTrue(west.dirX < -0.99 && abs(west.dirZ) < 0.01, "west points ${west.dirX}, ${west.dirZ}")
        assertTrue(east.dirX > 0.99 && abs(east.dirZ) < 0.01, "east points ${east.dirX}, ${east.dirZ}")
        assertEquals(-37, west.z)
        assertEquals(-37, east.z)
        assertEquals(61, found.trail.size)
        assertTrue(found.trail.contains(TrailMath.key(-90, -37)))
    }

    @Test
    fun `a line running along z runs off the map where there is no data`() {
        val grid = Grid()
        // New land stops where the trail does at the north end: past it you never loaded anything.
        grid.newLand(-85..-65, -310..-250)
        for (z in -300..-250) grid.oldChunk(-75, z)

        val found = grid.find()
        val south = assertNotNull(found.end(-75, -300), "no end at the far tip: ${found.ends}")
        val north = assertNotNull(found.end(-75, -250), "no end where the data stops: ${found.ends}")
        assertEquals(TrailMath.Kind.CLOSED, south.kind)
        assertEquals(TrailMath.Kind.OPEN, north.kind)
        assertEquals(-75, south.x)
        assertEquals(-75, north.x)
        assertTrue(south.dirZ < -0.99 && north.dirZ > 0.99)
    }

    @Test
    fun `a three-wide trail is still a trail`() {
        val grid = Grid()
        grid.newLand(-40..40, 190..260)
        for (z in 200..250) for (x in -1..1) grid.oldChunk(x, z)

        val found = grid.find()
        assertNotNull(found.end(0, 200), "ends: ${found.ends}")
        assertNotNull(found.end(0, 250), "ends: ${found.ends}")
    }

    /** Old land as a forceloaded line leaves it: every chunk within [radius] of the line, as squares. */
    private fun Grid.band(
        line: List<Pair<Int, Int>>,
        radius: Int,
    ) {
        for ((x, z) in line) for (i in -radius..radius) for (j in -radius..radius) oldChunk(x + i, z + j)
    }

    @Test
    fun `wide trails keep both ends, as their own sides are no branch`() {
        for (radius in 0..2) {
            val grid = Grid()
            grid.newLand(-460..-340, -60..20)
            // East along z = -10, then north-east, as the in-game test's trail.
            grid.band((-440..-400).map { it to -10 } + (1..20).map { -400 + it to -10 - it }, radius)
            val found = grid.find()
            assertNotNull(found.end(-440, -10), "radius $radius, no west end: ${found.ends}")
            assertNotNull(found.end(-380, -30), "radius $radius, no north-east end: ${found.ends}")
            assertTrue(found.ends.all { it.kind == TrailMath.Kind.CLOSED }, "radius $radius: ${found.ends}")
        }
    }

    @Test
    fun `a fat tip, as a forceloaded line leaves at its start, still ends there`() {
        val grid = Grid()
        grid.newLand(-480..-340, -30..30)
        // A trail three wide whose first chunks were held loaded with their neighbours: a block seven by four at its tip.
        grid.band((-440..-380).map { it to 0 }, 1)
        for (x in -443..-440) for (z in -3..3) grid.oldChunk(x, z)
        val found = grid.find()
        val tip = assertNotNull(found.end(-442, 0) ?: found.ends.firstOrNull { it.x <= -438 }, "no end at the fat tip: ${found.ends}")
        assertEquals(TrailMath.Kind.CLOSED, tip.kind)
        assertNotNull(found.end(-380, 0), "no end at the thin tip: ${found.ends}")
    }

    /**
     * A recorded view-distance-5 flight: a seven-wide trail whose last leg runs north-east. Its farthest chunk sits at
     * a corner of the wide tip, and the land past the tip has loaded only a few chunks out.
     */
    private val viewFiveTrail =
        listOf(
            "-34|",
            "-33|",
            "-32|",
            "-31|",
            "-30|                                                                          .........",
            "-29|                                                                         ...........",
            "-28|                                                                        .............",
            "-27|                                                                      ...............",
            "-26|                                                                     ................",
            "-25|                                                                    .................",
            "-24|                                                                   ..................",
            "-23|                                                                  .....ooooooo.......",
            "-22|                                                                  ....oooooooo.......",
            "-21|                                                                 ....ooooooooo.......",
            "-20|                                                                ....oooooo#ooo.......",
            "-19|                                                               .....ooooo#oooo......",
            "-18|                                                              ....oooooo#oooo.......",
            "-17|                                                             .....ooooo#oooooo.....",
            "-16|                                                            ....oooooo#ooooo.....",
            "-15|                                                           ....oooooo#oooooo....",
            "-14|                                                          ....oooooo#oooooo....",
            "-13|                                                         ....oooooo#oooooo....",
            "-12|                                                        .....ooooo#oooooo....",
            "-11|                                                       .....ooooo#oooooo.....",
            "-10|                                                      ....oooooo#oooooo.....",
            "-9|                                                     ....oooooo#oooooo.....",
            "-8|                                                    .....ooooo#oooooo.....",
            "-7|                                                 .......ooooo#oooooo.....",
            "-6|......................................................oooooo#ooooo......",
            "-5|.....................................................oooooo#oooooo.....",
            "-4|....................................................oooooo#ooooo......",
            "-3|...........oooooooooo...oo.oooo.o.oooooooo.oooooooo..oooo#ooooo......",
            "-2|............oooooooooooooooooooooooooooooooooooooooooooo#oooooo.....",
            "-1|............ooooooooooooooooooooooooooooooooooooooooooo#oooooo.....",
            "0|...........ooo#########################################oooooo.....",
            "1|............oooooooooooooooooooooooooooooooooooooooooooooooo.....",
            "2|...........oooooooooooooooooooooooooooooooooooooooooooooooo.....",
            "3|............ooooooooooooooooooooooooooooooooooooooooooooo......",
            "4|..............................................................",
            "5|.....................................o......................",
            "6|..........................................................",
            "7|                 .........",
            "8|",
            "9|",
            "10|",
            "11|",
            "12|",
            "13|",
            "14|",
        )

    @Test
    fun `a wide tip seen from close by still ends where the trail does`() {
        val grid = Grid()
        for (line in viewFiveTrail) {
            val z = line.substringBefore('|').toInt()
            for ((i, c) in line.substringAfter('|').withIndex()) {
                when (c) {
                    '.' -> grid.fresh.add(TrailMath.key(586 + i, z))
                    'o', '#' -> grid.old.add(TrailMath.key(586 + i, z))
                }
            }
        }
        val found = grid.find()
        val tip = assertNotNull(found.end(663, -20), "no end at the north-east tip: ${found.ends}")
        assertEquals(TrailMath.Kind.CLOSED, tip.kind)
        assertTrue(tip.dirX > 0.5 && tip.dirZ < -0.5, "heading out of the tip ${tip.dirX}, ${tip.dirZ}")
        assertNotNull(found.end(597, 2), "no end at the west tip: ${found.ends}")
    }

    @Test
    fun `a trail seen from close by is thin so far, the inside of an old region is not`() {
        val grid = Grid()
        // New land known south of a seven-wide band only; north of it nothing has loaded yet.
        grid.newLand(0..40, -8..-4)
        for (x in 0..40) for (z in -3..3) grid.oldChunk(x, z)
        assertTrue(!TrailMath.isThin(20, 0, grid.fresh), "proved thin with nothing seen to the north")
        assertTrue(TrailMath.isThinSoFar(20, 0, grid.fresh, grid.old))
        // A big old region with new land known only far off.
        val region = Grid()
        region.newLand(-30..30, -30..30)
        for (x in -20..20) for (z in -20..20) region.oldChunk(x, z)
        assertTrue(!TrailMath.isThinSoFar(0, 0, region.fresh, region.old))
        assertTrue(!TrailMath.isThinSoFar(15, 0, region.fresh, region.old))
    }

    @Test
    fun `the edge of a big old region is no trail`() {
        val grid = Grid()
        grid.newLand(-260..-140, 90..170)
        for (x in -260..-180) for (z in 90..170) grid.oldChunk(x, z)

        val found = grid.find()
        assertTrue(found.ends.isEmpty(), "ends: ${found.ends}")
        assertTrue(found.trail.isEmpty())
    }

    @Test
    fun `a trail joining a big old region has no end there`() {
        val grid = Grid()
        grid.newLand(-200..-20, -60..60)
        // Spawn-like old land in the east, the trail coming in from the west.
        for (x in -60..-20) for (z in -60..60) grid.oldChunk(x, z)
        for (x in -180..-61) grid.oldChunk(x, 3)

        val found = grid.find()
        assertNotNull(found.end(-180, 3), "ends: ${found.ends}")
        assertNull(found.ends.firstOrNull { it.x > -75 }, "an end at the region: ${found.ends}")
    }

    @Test
    fun `an L-shaped trail ends at its tips, not at the bend`() {
        val grid = Grid()
        grid.newLand(-20..70, -70..20)
        for (x in -10..40) grid.oldChunk(x, 10)
        for (z in -60..10) grid.oldChunk(40, z)

        val found = grid.find()
        assertNotNull(found.end(-10, 10), "ends: ${found.ends}")
        assertNotNull(found.end(40, -60), "ends: ${found.ends}")
        assertNull(found.end(40, 10), "an end at the bend: ${found.ends}")
    }

    @Test
    fun `short pieces and short trails are left out`() {
        val grid = Grid()
        grid.newLand(-50..50, -50..50)
        for (x in 0 until TrailMath.MIN_PIECE - 2) grid.oldChunk(x, -20)
        assertTrue(grid.find().ends.isEmpty())

        for (x in 0..14) grid.oldChunk(x, 20)
        assertTrue(grid.find(minLength = 16.0).ends.isEmpty())
        assertEquals(2, grid.find(minLength = 8.0).ends.size)
    }

    @Test
    fun `thin means new land on both sides along some axis`() {
        val fresh = LongOpenHashSet()
        fresh.add(TrailMath.key(-3, 10))
        assertTrue(!TrailMath.isThin(0, 10, fresh))
        fresh.add(TrailMath.key(4, 10))
        assertTrue(TrailMath.isThin(0, 10, fresh))
        // Too far on one side.
        fresh.remove(TrailMath.key(4, 10))
        fresh.add(TrailMath.key(5, 10))
        assertTrue(!TrailMath.isThin(0, 10, fresh))
        // Diagonal.
        fresh.add(TrailMath.key(2, 12))
        fresh.add(TrailMath.key(-2, 8))
        assertTrue(TrailMath.isThin(0, 10, fresh))
    }

    @Test
    fun `a branch off to one side is found, the way back is not`() {
        val trail = LongOpenHashSet()
        // Came in heading +x along z = -40; the trail goes on toward -z from x = -100.
        for (x in -110..-100) trail.add(TrailMath.key(x, -40))
        for (z in -48..-41) trail.add(TrailMath.key(-100, z))
        val branch = assertNotNull(TrailMath.branchDirection(-100, -40, 1.0, 0.0, 2.0, 0.0) { trail.contains(it) })
        assertTrue(branch[1] < 0 && abs(branch[0]) < abs(branch[1]), "branch ${branch.toList()}")

        val straight = LongOpenHashSet()
        for (x in -110..-100) straight.add(TrailMath.key(x, -40))
        assertNull(TrailMath.branchDirection(-100, -40, 1.0, 0.0, 2.0, 0.0) { straight.contains(it) })
    }

    @Test
    fun `a cancelled search gives nothing`() {
        val grid = Grid()
        grid.newLand(-135..-45, -47..-27)
        for (x in -120..-60) grid.oldChunk(x, -37)
        assertNull(TrailMath.find(grid.fresh, grid.old, 16.0, 0.5) { true })
    }

    private companion object {
        /** How far from a trail's tip its end may sit: the walk that finds it steps up to four chunks at a time. */
        const val TIP = 3
    }
}
