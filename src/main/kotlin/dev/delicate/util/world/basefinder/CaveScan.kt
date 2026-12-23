package dev.delicate.util.world.basefinder

import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet

/** What a block is, as far as the cave checks care. */
object CellKind {
    /** Plain air: what the world's own caves are made of since 1.18, and what every mined or removed block leaves. */
    const val AIR = 0

    /** Cave air: what dungeons, mineshafts, strongholds and (before 1.18, or 26.3 in the Nether) carved caves are made of. */
    const val CAVE = 1

    /** Anything else, liquids included. */
    const val SOLID = 2

    /** In a chunk that has not arrived yet: the answer must wait. */
    const val UNLOADED = 3

    /** Past the reach of a scan: whatever reaches here is too big to be a dug pocket. */
    const val BEYOND = 4
}

/** Reads [CellKind]s by world position. */
fun interface CellGrid {
    fun kind(
        x: Int,
        y: Int,
        z: Int,
    ): Int
}

/** A block position packed into a long, laid out as Minecraft's BlockPos.asLong so the two agree. */
object Cell {
    fun pack(
        x: Int,
        y: Int,
        z: Int,
    ): Long = ((x.toLong() and 0x3FFFFFFL) shl 38) or ((z.toLong() and 0x3FFFFFFL) shl 12) or (y.toLong() and 0xFFFL)

    fun x(packed: Long): Int = (packed shr 38).toInt()

    fun y(packed: Long): Int = ((packed shl 52) shr 52).toInt()

    fun z(packed: Long): Int = ((packed shl 26) shr 38).toInt()
}

/**
 * One connected body of plain air found from cave air, and how it ended: [Status.CLOSED] when stone and cave air shut
 * it in, [Status.OPEN] when it ran into the sky, a big cave or past [PocketFinder.cap], [Status.UNLOADED] when it ran
 * into a chunk not loaded yet.
 */
class Pocket(
    /** Its blocks; left empty for an open pocket, which nothing judges. */
    val cells: LongArray,
    val status: Status,
    /** Faces it shares with cave air. */
    val caveFaces: Int,
    /** The lowest packed cave-air cell touching it, which decides the one chunk that counts it. */
    val firstContact: Long,
    /** How many blocks were explored, which for an open pocket is where the search stopped. */
    val size: Int = cells.size,
) {
    enum class Status { CLOSED, OPEN, UNLOADED }
}

/**
 * Finds the pockets of plain air that touch cave air. One bigger than [cap] cells is a natural cave; what is left are
 * dug holes, removed blocks and removed portals. One finder serves one chunk scan at a time; [reset] it between scans.
 */
class PocketFinder(
    val cap: Int = DEFAULT_CAP,
) {
    private val visited = LongOpenHashSet()

    /** Cells of bodies already found open, so another seed in the same cave stops at once. */
    private val open = LongOpenHashSet()
    private val stack = LongArrayList()
    private val cells = LongArrayList()

    fun reset() {
        visited.clear()
        open.clear()
    }

    /** Whether [packed] already belongs to a pocket found since the last [reset]. */
    fun seen(packed: Long) = visited.contains(packed)

    /** The pocket holding the plain-air cell at [x], [y], [z], or null when that cell was already explored. */
    fun explore(
        grid: CellGrid,
        x: Int,
        y: Int,
        z: Int,
    ): Pocket? {
        val start = Cell.pack(x, y, z)
        if (!visited.add(start)) return null
        stack.clear()
        cells.clear()
        stack.add(start)

        var status = Pocket.Status.CLOSED
        var caveFaces = 0
        var firstContact = Long.MAX_VALUE

        while (!stack.isEmpty) {
            val packed = stack.removeLong(stack.size - 1)
            cells.add(packed)
            if (cells.size > cap) {
                status = Pocket.Status.OPEN
                break
            }
            val cx = Cell.x(packed)
            val cy = Cell.y(packed)
            val cz = Cell.z(packed)
            for (d in 0 until 6) {
                val nx = cx + DX[d]
                val ny = cy + DY[d]
                val nz = cz + DZ[d]
                when (grid.kind(nx, ny, nz)) {
                    CellKind.AIR -> {
                        val next = Cell.pack(nx, ny, nz)
                        if (open.contains(next)) status = Pocket.Status.OPEN
                        if (visited.add(next)) stack.add(next)
                    }

                    CellKind.CAVE -> {
                        caveFaces++
                        val contact = Cell.pack(nx, ny, nz)
                        if (contact < firstContact) firstContact = contact
                    }

                    CellKind.UNLOADED -> if (status == Pocket.Status.CLOSED) status = Pocket.Status.UNLOADED

                    CellKind.BEYOND -> status = Pocket.Status.OPEN
                }
            }
            if (status == Pocket.Status.OPEN) break
        }

        if (status == Pocket.Status.OPEN) {
            // The rest of this body is cave too: mark what was reached so later seeds in it stop at once.
            for (i in 0 until cells.size) open.add(cells.getLong(i))
            for (i in 0 until stack.size) open.add(stack.getLong(i))
            // Nobody looks at an open pocket's blocks: keep them out of the garbage.
            return Pocket(NO_CELLS, status, caveFaces, firstContact, cells.size)
        }
        return Pocket(cells.toLongArray(), status, caveFaces, firstContact)
    }

    companion object {
        private val NO_CELLS = LongArray(0)

        /** A portal 23 by 23 is 529 cells; a dug tunnel between two cave rooms is usually far less. */
        const val DEFAULT_CAP = 600

        private val DX = intArrayOf(1, -1, 0, 0, 0, 0)
        private val DY = intArrayOf(0, 0, 1, -1, 0, 0)
        private val DZ = intArrayOf(0, 0, 0, 0, 1, -1)
    }
}

/**
 * Whether a pocket is the hole a removed nether portal leaves: one block thick, 4 by 5 to 23 by 23 with its frame, the
 * whole opening and nearly all of the frame gone, standing in cave air.
 */
object PortalShape {
    private const val MIN_WIDTH = 4
    private const val MIN_HEIGHT = 5
    private const val MAX_SIDE = 23

    /** Share of the pocket that must lie in the portal's plane; the rest may be a dug way in. */
    private const val IN_PLANE = 0.85

    /** Share of the frame, corners aside, that must be gone. */
    private const val FRAME_GONE = 0.9

    /** Share of the faces in front of and behind it that must be cave air. */
    private const val CAVE_FRONT = 0.25

    fun matches(
        pocket: Pocket,
        grid: CellGrid,
    ): Boolean {
        if (pocket.status != Pocket.Status.CLOSED) return false
        val cells = pocket.cells
        if (cells.size < (MIN_WIDTH * MIN_HEIGHT) - 4 || cells.size > MAX_SIDE * MAX_SIDE + 40) return false
        return matchesPlane(cells, grid, alongX = true) || matchesPlane(cells, grid, alongX = false)
    }

    /** [alongX]: the portal runs along x, so its plane is one z; otherwise along z, at one x. */
    private fun matchesPlane(
        cells: LongArray,
        grid: CellGrid,
        alongX: Boolean,
    ): Boolean {
        val counts = HashMap<Int, Int>()
        for (c in cells) counts.merge(if (alongX) Cell.z(c) else Cell.x(c), 1, Int::plus)
        val (plane, inPlane) = counts.maxByOrNull { it.value } ?: return false
        if (inPlane < cells.size * IN_PLANE) return false

        var minH = Int.MAX_VALUE
        var maxH = Int.MIN_VALUE
        var minY = Int.MAX_VALUE
        var maxY = Int.MIN_VALUE
        val present = HashSet<Long>()
        for (c in cells) {
            if ((if (alongX) Cell.z(c) else Cell.x(c)) != plane) continue
            val h = if (alongX) Cell.x(c) else Cell.z(c)
            val y = Cell.y(c)
            if (h < minH) minH = h
            if (h > maxH) maxH = h
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            present.add(flat(h, y))
        }
        val width = maxH - minH + 1
        val height = maxY - minY + 1
        if (width !in MIN_WIDTH..MAX_SIDE || height !in MIN_HEIGHT..MAX_SIDE) return false

        // The opening, everything inside the frame, is gone completely.
        for (h in minH + 1 until maxH) for (y in minY + 1 until maxY) if (flat(h, y) !in present) return false

        // The frame, corners aside, is nearly all gone too.
        var ring = 0
        var gone = 0
        for (h in minH + 1 until maxH) {
            ring += 2
            if (flat(h, minY) in present) gone++
            if (flat(h, maxY) in present) gone++
        }
        for (y in minY + 1 until maxY) {
            ring += 2
            if (flat(minH, y) in present) gone++
            if (flat(maxH, y) in present) gone++
        }
        if (gone < ring * FRAME_GONE) return false

        // It stood in a cave: the blocks in front of it and behind it are mostly cave air.
        var faces = 0
        var cave = 0
        for (flatCell in present) {
            val h = (flatCell shr 32).toInt()
            val y = flatCell.toInt()
            for (side in intArrayOf(-1, 1)) {
                faces++
                val kind = if (alongX) grid.kind(h, y, plane + side) else grid.kind(plane + side, y, h)
                if (kind == CellKind.CAVE) cave++
            }
        }
        return cave >= faces * CAVE_FRONT
    }

    private fun flat(
        h: Int,
        y: Int,
    ): Long = (h.toLong() shl 32) or (y.toLong() and 0xFFFFFFFFL)
}

/**
 * Which pockets look dug by a player. Since 1.18 the world's own caves are plain air, and where they cut through
 * mineshafts and dungeons they leave scraps of it in cave air. So only a straight, axis-aligned tunnel at least one by
 * two across and five long counts; natural scraps are one block high.
 */
object DigShape {
    private const val TUNNEL_MIN_SIDE = 2
    private const val TUNNEL_MAX_SIDE = 3
    private const val TUNNEL_LENGTH = 5

    /** Share of its box a tunnel must fill. */
    private const val TUNNEL_FILL = 0.85

    fun dug(pocket: Pocket): Boolean = tunnel(pocket)

    fun tunnel(pocket: Pocket): Boolean {
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var minZ = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        var maxZ = Int.MIN_VALUE
        for (c in pocket.cells) {
            val x = Cell.x(c)
            val y = Cell.y(c)
            val z = Cell.z(c)
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (z < minZ) minZ = z
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            if (z > maxZ) maxZ = z
        }
        val sides = intArrayOf(maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1).also { it.sort() }
        if (sides[1] !in TUNNEL_MIN_SIDE..TUNNEL_MAX_SIDE || sides[2] < TUNNEL_LENGTH) return false
        return pocket.size >= sides[0].toLong() * sides[1] * sides[2] * TUNNEL_FILL
    }
}
