package dev.delicate.util.world.basefinder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CaveScanTest {
    /** Stone everywhere unless set; [unloadedFromX] marks a column of chunks as not arrived. */
    private class Grid(
        val unloadedFromX: Int = Int.MAX_VALUE,
    ) : CellGrid {
        val cells = HashMap<Long, Int>()

        fun set(
            x: Int,
            y: Int,
            z: Int,
            kind: Int,
        ) {
            cells[Cell.pack(x, y, z)] = kind
        }

        fun fill(
            x1: Int,
            y1: Int,
            z1: Int,
            x2: Int,
            y2: Int,
            z2: Int,
            kind: Int,
        ) {
            for (x in x1..x2) for (y in y1..y2) for (z in z1..z2) set(x, y, z, kind)
        }

        override fun kind(
            x: Int,
            y: Int,
            z: Int,
        ): Int = if (x >= unloadedFromX) CellKind.UNLOADED else cells[Cell.pack(x, y, z)] ?: CellKind.SOLID
    }

    @Test
    fun packingKeepsNegativeCoordinates() {
        for ((x, y, z) in listOf(Triple(0, 0, 0), Triple(-1, -64, -1), Triple(29_999_999, 319, -29_999_999), Triple(-123, 5, 456))) {
            val packed = Cell.pack(x, y, z)
            assertEquals(x, Cell.x(packed))
            assertEquals(y, Cell.y(packed))
            assertEquals(z, Cell.z(packed))
        }
    }

    @Test
    fun aRemovedTorchInCaveAirIsAClosedPocketOfOne() {
        val grid = Grid()
        grid.fill(0, 10, 0, 8, 14, 8, CellKind.CAVE)
        grid.set(4, 11, 4, CellKind.AIR)
        val pocket = assertNotNull(PocketFinder().explore(grid, 4, 11, 4))
        assertEquals(Pocket.Status.CLOSED, pocket.status)
        assertEquals(1, pocket.size)
        assertEquals(6, pocket.caveFaces)
        assertFalse(PortalShape.matches(pocket, grid))
    }

    @Test
    fun aTunnelDugBetweenTwoCaveRoomsIsOnePocket() {
        val grid = Grid()
        grid.fill(0, 10, 0, 5, 13, 5, CellKind.CAVE)
        grid.fill(26, 10, 0, 31, 13, 5, CellKind.CAVE)
        grid.fill(6, 10, 2, 25, 11, 2, CellKind.AIR)
        val pocket = assertNotNull(PocketFinder().explore(grid, 10, 10, 2))
        assertEquals(Pocket.Status.CLOSED, pocket.status)
        assertEquals(40, pocket.size)
        assertEquals(4, pocket.caveFaces)
        assertFalse(PortalShape.matches(pocket, grid))
    }

    @Test
    fun aWholeCaveOfPlainAirIsOpenAndStopsTheNextSeed() {
        val grid = Grid()
        grid.fill(0, 0, 0, 30, 20, 30, CellKind.AIR)
        grid.fill(31, 5, 5, 33, 7, 7, CellKind.CAVE)
        val finder = PocketFinder(cap = 200)
        val pocket = assertNotNull(finder.explore(grid, 30, 6, 6))
        assertEquals(Pocket.Status.OPEN, pocket.status)
        // Another seed elsewhere in the same cave runs into what was found open.
        val again = assertNotNull(finder.explore(grid, 2, 2, 2))
        assertEquals(Pocket.Status.OPEN, again.status)
        assertNull(finder.explore(grid, 30, 6, 6))
    }

    @Test
    fun aPocketReachingAChunkNotYetSentWaits() {
        val grid = Grid(unloadedFromX = 16)
        grid.fill(10, 10, 0, 14, 12, 4, CellKind.CAVE)
        grid.fill(15, 10, 2, 15, 11, 2, CellKind.AIR)
        val pocket = assertNotNull(PocketFinder().explore(grid, 15, 10, 2))
        assertEquals(Pocket.Status.UNLOADED, pocket.status)
    }

    /** A cave room with a portal-sized sheet of plain air standing in it, along x at z = 5. */
    private fun portalRoom(
        width: Int,
        height: Int,
        corners: Boolean,
    ): Grid {
        val grid = Grid()
        grid.fill(0, 9, 0, width + 6, height + 12, 10, CellKind.CAVE)
        for (h in 0 until width) {
            for (y in 0 until height) {
                val corner = (h == 0 || h == width - 1) && (y == 0 || y == height - 1)
                if (corner && !corners) continue
                grid.set(3 + h, 10 + y, 5, CellKind.AIR)
            }
        }
        return grid
    }

    @Test
    fun aRemovedPortalIsFoundWithOrWithoutCorners() {
        for (corners in listOf(true, false)) {
            val grid = portalRoom(4, 5, corners)
            val pocket = assertNotNull(PocketFinder().explore(grid, 4, 11, 5))
            assertEquals(if (corners) 20 else 16, pocket.size)
            assertTrue(PortalShape.matches(pocket, grid), "corners=$corners")
        }
        val big = portalRoom(10, 8, corners = false)
        val pocket = assertNotNull(PocketFinder().explore(big, 5, 12, 5))
        assertTrue(PortalShape.matches(pocket, big))
    }

    @Test
    fun aPortalSheetAlongZIsFoundToo() {
        val grid = Grid()
        grid.fill(0, 9, 0, 10, 20, 12, CellKind.CAVE)
        for (h in 0 until 4) for (y in 0 until 5) grid.set(5, 10 + y, 3 + h, CellKind.AIR)
        val pocket = assertNotNull(PocketFinder().explore(grid, 5, 11, 4))
        assertTrue(PortalShape.matches(pocket, grid))
    }

    @Test
    fun shapesThatAreNotPortalsAreNot() {
        // Too small for even the smallest frame.
        val small = portalRoom(3, 4, corners = true)
        assertFalse(PortalShape.matches(PocketFinder().explore(small, 4, 11, 5)!!, small))

        // A hole in the middle of the opening: the portal was never fully removed.
        val holed = portalRoom(4, 5, corners = true)
        holed.set(4, 12, 5, CellKind.SOLID)
        assertFalse(PortalShape.matches(PocketFinder().explore(holed, 4, 11, 5)!!, holed))

        // A cube of air is no sheet.
        val cube = Grid()
        cube.fill(0, 0, 0, 12, 12, 12, CellKind.CAVE)
        cube.fill(3, 3, 3, 7, 7, 7, CellKind.AIR)
        assertFalse(PortalShape.matches(PocketFinder().explore(cube, 4, 4, 4)!!, cube))

        // The same sheet sealed in stone, with no cave air in front or behind, stood in no cave.
        val sealed = Grid()
        sealed.fill(3, 10, 5, 6, 14, 5, CellKind.AIR)
        sealed.set(7, 12, 5, CellKind.CAVE)
        val pocket = PocketFinder().explore(sealed, 4, 11, 5)!!
        assertEquals(Pocket.Status.CLOSED, pocket.status)
        assertFalse(PortalShape.matches(pocket, sealed))
    }

    @Test
    fun theFirstContactDecidesOneOwner() {
        // The same pocket found from either end gives the same first contact.
        val grid = Grid()
        grid.fill(0, 10, 0, 5, 13, 5, CellKind.CAVE)
        grid.fill(26, 10, 0, 31, 13, 5, CellKind.CAVE)
        grid.fill(6, 10, 2, 25, 11, 2, CellKind.AIR)
        val fromLeft = PocketFinder().explore(grid, 6, 10, 2)!!
        val fromRight = PocketFinder().explore(grid, 25, 11, 2)!!
        assertEquals(fromLeft.firstContact, fromRight.firstContact)
    }

    @Test
    fun onlyTunnelsShapedByHandCount() {
        // A removed torch is a closed pocket, but the world leaves single holes like it in cave air itself.
        val torch = Grid()
        torch.fill(0, 10, 0, 8, 14, 8, CellKind.CAVE)
        torch.set(4, 11, 4, CellKind.AIR)
        assertFalse(DigShape.dug(PocketFinder().explore(torch, 4, 11, 4)!!))

        // A straight tunnel, one by two, is dug; so is a two by two one.
        val tunnel = Grid()
        tunnel.fill(0, 10, 0, 5, 13, 5, CellKind.CAVE)
        tunnel.fill(6, 10, 2, 25, 11, 2, CellKind.AIR)
        assertTrue(DigShape.dug(PocketFinder().explore(tunnel, 10, 10, 2)!!))
        val wide = Grid()
        wide.fill(0, 10, 0, 5, 13, 5, CellKind.CAVE)
        wide.fill(6, 10, 2, 12, 11, 3, CellKind.AIR)
        assertTrue(DigShape.dug(PocketFinder().explore(wide, 8, 10, 2)!!))

        // A row of holes one block high is what a mineshaft's top layer leaves: not a tunnel anyone walks.
        val row = Grid()
        row.fill(0, 10, 0, 2, 12, 8, CellKind.CAVE)
        row.fill(3, 12, 4, 10, 12, 4, CellKind.AIR)
        assertFalse(DigShape.dug(PocketFinder().explore(row, 3, 12, 4)!!))

        // Too short to tell from a scrap.
        val short = Grid()
        short.fill(0, 10, 0, 2, 12, 8, CellKind.CAVE)
        short.fill(3, 10, 4, 6, 11, 4, CellKind.AIR)
        assertFalse(DigShape.dug(PocketFinder().explore(short, 3, 10, 4)!!))

        // A winding noodle cave cut off by a corridor is the world's own.
        val noodle = Grid()
        noodle.fill(0, 10, 0, 2, 12, 20, CellKind.CAVE)
        val moves = listOf(intArrayOf(1, 0, 0), intArrayOf(0, 0, 1), intArrayOf(1, 0, 0), intArrayOf(0, 1, 0), intArrayOf(1, 0, 0), intArrayOf(0, 0, -1), intArrayOf(1, 0, 0), intArrayOf(0, -1, 0))
        var x = 3
        var y = 11
        var z = 10
        noodle.set(x, y, z, CellKind.AIR)
        for (step in 0 until 24) {
            val move = moves[step % moves.size]
            x += move[0]
            y += move[1]
            z += move[2]
            noodle.set(x, y, z, CellKind.AIR)
        }
        val piece = PocketFinder().explore(noodle, 3, 11, 10)!!
        assertEquals(Pocket.Status.CLOSED, piece.status)
        assertFalse(DigShape.dug(piece), "noodle piece of ${piece.size}")

        // A wide room is no tunnel, however square.
        val room = Grid()
        room.fill(0, 10, 0, 2, 14, 8, CellKind.CAVE)
        room.fill(3, 10, 0, 8, 13, 8, CellKind.AIR)
        assertFalse(DigShape.dug(PocketFinder().explore(room, 3, 10, 0)!!))
    }
}
