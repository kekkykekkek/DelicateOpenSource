package dev.delicate.util.player

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.IdentityHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A way round something big between a steered glide and its goal: a wall with one gap, a tunnel, a building, a maze.
 * [FlightClearance] still flies every tick; this gives it a better point to fly at.
 *
 * The client thread reads the solid and liquid cells in a box round us and the goal (up to 96x64x96); a worker thread
 * runs A* over it and pulls the path tight into straight legs. [carrot] gives the farthest point still in clear view,
 * and drops the route once the goal is.
 *
 * One instance per user; [carrot] and [reset] are for the client thread. With [avoidLiquids] off, water and lava count
 * as open air.
 */
class FlightRoute(
    private val avoidLiquids: Boolean = true,
) {
    /** One finished search: the legs' ends from our position to the goal (feet positions), and what it cost. */
    class Plan(
        val points: List<Vec3>,
        val goal: Vec3,
        /** The search reached the goal; else the route ends at the nearest point to it that it could reach. */
        val reached: Boolean,
        val expanded: Int,
        val tick: Int,
    )

    private var pending: Future<Plan?>? = null
    private var plan: Plan? = null
    private var asked = Int.MIN_VALUE / 2

    /** Index of the route point being flown at; those before it are behind us. */
    private var next = 1

    /** The route being followed, or null. */
    val route: Plan? get() = plan

    fun reset() {
        pending?.cancel(true)
        pending = null
        plan = null
        next = 1
    }

    /**
     * Where to fly this tick on the way to [goal] (a feet position), or null to fly at it directly: it is in clear
     * view, no route has come back yet, or the last one could not reach it. [stuck]: the look-ahead keeps turning off
     * the way, so a first route is worth asking for; a held one is refreshed every few ticks.
     */
    fun carrot(
        player: LocalPlayer,
        goal: Vec3,
        stuck: Boolean,
    ): Vec3? {
        val now = player.tickCount
        pending?.takeIf { it.isDone }?.let { done ->
            pending = null
            runCatching { done.get() }.getOrNull()?.let {
                plan = it
                next = 1
            }
        }
        val level = player.level()
        val cells = FlightClearance.LevelCells(level)
        val box = player.boundingBox
        val feet = player.position()
        val liquid = if (avoidLiquids) 0.0 else FlightClearance.NO_LIQUID
        if (FlightClearance.clear(cells, box, goal.subtract(feet), VIEW_MARGIN, liquid)) {
            plan = null
            return null
        }
        val held = plan?.takeIf { now - it.tick <= STALE_TICKS }
        if (held == null) plan = null
        val due = if (held == null) stuck else now - held.tick >= REPLAN_TICKS || held.goal.distanceTo(goal) > MOVED_FAR
        if (due && pending == null && now - asked >= REPLAN_TICKS) {
            asked = now
            pending = request(level, feet, goal, now)
        }
        // A route that could not reach the goal is only used once a search gets through; it is asked for again all the
        // same.
        val route = held?.takeIf { it.reached } ?: return null
        for (i in route.points.indices.reversed()) {
            if (i < next) break
            if (FlightClearance.clear(cells, box, route.points[i].subtract(feet), VIEW_MARGIN, liquid)) {
                next = i
                return route.points[i]
            }
        }
        return route.points.getOrNull(next)
    }

    /** Reads the grid here and hands the search to the worker. */
    private fun request(
        level: Level,
        from: Vec3,
        goal: Vec3,
        tick: Int,
    ): Future<Plan?> {
        val grid = Grid.read(level, from, goal)
        return worker.submit<Plan?> { Search.run(grid, from, goal, tick, avoidLiquids) }
    }

    /**
     * Cells of a box of the level read at one moment, for the worker: [FlightClearance.SOLID] and
     * [FlightClearance.LIQUID] bits, 0 for air and anything outside.
     */
    class Grid(
        val x0: Int,
        val y0: Int,
        val z0: Int,
        val nx: Int,
        val ny: Int,
        val nz: Int,
        val cells: ByteArray,
    ) : FlightClearance.Cells {
        override fun at(
            x: Int,
            y: Int,
            z: Int,
        ): Int {
            val i = x - x0
            val j = y - y0
            val k = z - z0
            if (i < 0 || j < 0 || k < 0 || i >= nx || j >= ny || k >= nz) return 0
            return cells[(j * nz + k) * nx + i].toInt()
        }

        companion object {
            /** The box round [a] and [b], padded and capped, read section by section. */
            fun read(
                level: Level,
                a: Vec3,
                b: Vec3,
            ): Grid {
                val (x0, nx) = span(a.x, b.x, MAX_ACROSS)
                val (z0, nz) = span(a.z, b.z, MAX_ACROSS)
                val (yLow, yCount) = span(a.y, b.y, MAX_UP)
                val y0 = max(yLow, level.minY)
                val ny = max(1, min(yLow + yCount, level.maxY + 1) - y0)
                val cells = ByteArray(nx * ny * nz)
                val kinds = IdentityHashMap<BlockState, Byte>()
                val cursor = BlockPos.MutableBlockPos()
                for (cx in (x0 shr 4)..((x0 + nx - 1) shr 4)) {
                    for (cz in (z0 shr 4)..((z0 + nz - 1) shr 4)) {
                        val xs = max(x0, cx shl 4)..min(x0 + nx - 1, (cx shl 4) + 15)
                        val zs = max(z0, cz shl 4)..min(z0 + nz - 1, (cz shl 4) + 15)
                        if (!level.chunkSource.hasChunk(cx, cz)) {
                            // Not loaded: nothing known, so nothing to fly through.
                            for (y in y0 until y0 + ny) for (z in zs) for (x in xs) cells[((y - y0) * nz + (z - z0)) * nx + (x - x0)] = FlightClearance.SOLID.toByte()
                            continue
                        }
                        val chunk = level.getChunk(cx, cz)
                        for (sy in (y0 shr 4)..((y0 + ny - 1) shr 4)) {
                            val index = level.getSectionIndexFromSectionY(sy)
                            if (index < 0 || index >= chunk.sections.size) continue
                            val section = chunk.getSection(index)
                            if (section.hasOnlyAir()) continue
                            for (y in max(y0, sy shl 4)..min(y0 + ny - 1, (sy shl 4) + 15)) {
                                for (z in zs) {
                                    for (x in xs) {
                                        val state = section.getBlockState(x and 15, y and 15, z and 15)
                                        if (state.isAir) continue
                                        val kind = kinds.getOrPut(state) { FlightClearance.cellOf(level, state, cursor.set(x, y, z)).toByte() }
                                        if (kind.toInt() != 0) cells[((y - y0) * nz + (z - z0)) * nx + (x - x0)] = kind
                                    }
                                }
                            }
                        }
                    }
                }
                return Grid(x0, y0, z0, nx, ny, nz, cells)
            }

            /** Start and size along one axis: both ends padded, at most [most] cells, kept round [a] when it must be cut. */
            private fun span(
                a: Double,
                b: Double,
                most: Int,
            ): Pair<Int, Int> {
                val low = floor(min(a, b)).toInt() - PAD
                val high = floor(max(a, b)).toInt() + PAD
                if (high - low + 1 <= most) return low to (high - low + 1)
                val here = floor(a).toInt()
                val start = if (b < a) here + PAD - most + 1 else here - PAD
                return start to most
            }
        }
    }

    /** A* over a [Grid], on the worker thread only; its arrays are kept between searches. */
    private object Search {
        private var g = FloatArray(0)
        private var parent = IntArray(0)
        private var stamp = IntArray(0)
        private var closed = IntArray(0)
        private var free = ByteArray(0)
        private var round = 0
        private var heapNodes = IntArray(HEAP_START)
        private var heapKeys = FloatArray(HEAP_START)
        private var heapSize = 0

        fun run(
            grid: Grid,
            from: Vec3,
            goal: Vec3,
            tick: Int,
            avoidLiquids: Boolean = true,
        ): Plan? {
            val n = grid.nx * grid.ny * grid.nz
            if (stamp.size < n) {
                g = FloatArray(n)
                parent = IntArray(n)
                stamp = IntArray(n)
                closed = IntArray(n)
                free = ByteArray(n)
                round = 0
            }
            round++
            // Open cells, once: air, with no water or lava in the margin under it (or, liquids allowed, anything not solid).
            val layer = grid.nx * grid.nz
            for (i in 0 until n) {
                if (!avoidLiquids) {
                    free[i] = if (grid.cells[i].toInt() and FlightClearance.SOLID == 0) 1 else 0
                    continue
                }
                var open = grid.cells[i].toInt() == 0
                if (open) {
                    for (d in 1..LIQUID_CELLS) {
                        val below = i - d * layer
                        if (below < 0) break
                        if (grid.cells[below].toInt() and FlightClearance.LIQUID != 0) {
                            open = false
                            break
                        }
                    }
                }
                free[i] = if (open) 1 else 0
            }
            val start = indexOf(grid, from) ?: return null
            // A goal brushing a wall, or in the margin over water, has its own cell closed: aim for the nearest open one.
            val end = nearestOpen(grid, indexOf(grid, goal) ?: clampedIndex(grid, goal))
            val ex = end % grid.nx
            val ez = (end / grid.nx) % grid.nz
            val ey = end / (grid.nx * grid.nz)
            heapSize = 0
            touch(start, 0f, -1)
            push(start, heuristic(start, grid, ex, ey, ez))
            var best = start
            var bestH = Float.MAX_VALUE
            var expanded = 0
            var reached = false
            while (heapSize > 0 && expanded < MAX_EXPANDED) {
                val node = pop()
                if (closed[node] == round) continue
                closed[node] = round
                expanded++
                if (node == end) {
                    reached = true
                    best = node
                    break
                }
                val h = heuristic(node, grid, ex, ey, ez)
                if (h < bestH) {
                    bestH = h
                    best = node
                }
                val x = node % grid.nx
                val z = (node / grid.nx) % grid.nz
                val y = node / (grid.nx * grid.nz)
                val base = g[node]
                val dear = if (besideWall(grid, x, y, z)) NEAR_WALL else 1f
                for (m in MOVES) {
                    val nx = x + m.dx
                    val ny = y + m.dy
                    val nz = z + m.dz
                    if (!open(grid, nx, ny, nz)) continue
                    if (m.corners.any { (cx, cy, cz) -> !open(grid, x + cx, y + cy, z + cz) }) continue
                    val next = (ny * grid.nz + nz) * grid.nx + nx
                    if (closed[next] == round) continue
                    val cost = base + m.length * dear
                    if (stamp[next] == round && g[next] <= cost) continue
                    touch(next, cost, node)
                    push(next, cost + WEIGHT * heuristic(next, grid, ex, ey, ez))
                }
            }
            val cells = ArrayList<Int>()
            var at = best
            while (at >= 0) {
                cells += at
                at = parent[at]
            }
            cells.reverse()
            val points = pull(grid, cells.map { pointOf(grid, it) }.toMutableList().also { it[0] = from }, avoidLiquids)
            return Plan(points, goal, reached, expanded, tick)
        }

        /** [node] if it is open, else the nearest open cell within [SNAP_CELLS], else [node]. */
        private fun nearestOpen(
            grid: Grid,
            node: Int,
        ): Int {
            if (free[node].toInt() != 0) return node
            val x = node % grid.nx
            val z = (node / grid.nx) % grid.nz
            val y = node / (grid.nx * grid.nz)
            var best = node
            var bestD = Int.MAX_VALUE
            for (dx in -SNAP_CELLS..SNAP_CELLS) {
                for (dy in -SNAP_CELLS..SNAP_CELLS) {
                    for (dz in -SNAP_CELLS..SNAP_CELLS) {
                        val d = dx * dx + dy * dy + dz * dz
                        if (d >= bestD || !open(grid, x + dx, y + dy, z + dz)) continue
                        bestD = d
                        best = ((y + dy) * grid.nz + (z + dz)) * grid.nx + (x + dx)
                    }
                }
            }
            return best
        }

        /** Straight legs: from each corner, on to the farthest path point a box can fly to straight. */
        private fun pull(
            grid: Grid,
            path: List<Vec3>,
            avoidLiquids: Boolean,
        ): List<Vec3> {
            val liquid = if (avoidLiquids) FlightClearance.LIQUID_MARGIN else FlightClearance.NO_LIQUID
            if (path.size <= 2) return path
            val out = arrayListOf(path[0])
            var anchor = 0
            var i = 2
            while (i < path.size) {
                if (!FlightClearance.clear(grid, boxAt(path[anchor]), path[i].subtract(path[anchor]), VIEW_MARGIN, liquid)) {
                    anchor = i - 1
                    out += path[anchor]
                }
                i++
            }
            out += path.last()
            return out
        }

        private fun boxAt(feet: Vec3) = AABB(feet.x - HALF_WIDTH, feet.y, feet.z - HALF_WIDTH, feet.x + HALF_WIDTH, feet.y + HEIGHT, feet.z + HALF_WIDTH)

        /** A cell a gliding box can be in (see the open cells worked out in [run]); nothing outside the grid. */
        private fun open(
            grid: Grid,
            x: Int,
            y: Int,
            z: Int,
        ): Boolean {
            if (x < 0 || y < 0 || z < 0 || x >= grid.nx || y >= grid.ny || z >= grid.nz) return false
            return free[(y * grid.nz + z) * grid.nx + x].toInt() != 0
        }

        private fun besideWall(
            grid: Grid,
            x: Int,
            y: Int,
            z: Int,
        ): Boolean {
            for (m in FACES) {
                val nx = x + m.dx
                val ny = y + m.dy
                val nz = z + m.dz
                if (nx < 0 || ny < 0 || nz < 0 || nx >= grid.nx || ny >= grid.ny || nz >= grid.nz) continue
                if (grid.cells[(ny * grid.nz + nz) * grid.nx + nx].toInt() and FlightClearance.SOLID != 0) return true
            }
            return false
        }

        private fun heuristic(
            node: Int,
            grid: Grid,
            ex: Int,
            ey: Int,
            ez: Int,
        ): Float {
            val a = abs(node % grid.nx - ex)
            val b = abs((node / grid.nx) % grid.nz - ez)
            val c = abs(node / (grid.nx * grid.nz) - ey)
            val high = max(a, max(b, c))
            val low = min(a, min(b, c))
            val mid = a + b + c - high - low
            return (high + (SQRT2 - 1f) * mid + (SQRT3 - SQRT2) * low)
        }

        private fun indexOf(
            grid: Grid,
            p: Vec3,
        ): Int? {
            val x = floor(p.x).toInt() - grid.x0
            val y = floor(p.y + CELL_LIFT).toInt() - grid.y0
            val z = floor(p.z).toInt() - grid.z0
            if (x < 0 || y < 0 || z < 0 || x >= grid.nx || y >= grid.ny || z >= grid.nz) return null
            return (y * grid.nz + z) * grid.nx + x
        }

        private fun clampedIndex(
            grid: Grid,
            p: Vec3,
        ): Int {
            val x = (floor(p.x).toInt() - grid.x0).coerceIn(0, grid.nx - 1)
            val y = (floor(p.y + CELL_LIFT).toInt() - grid.y0).coerceIn(0, grid.ny - 1)
            val z = (floor(p.z).toInt() - grid.z0).coerceIn(0, grid.nz - 1)
            return (y * grid.nz + z) * grid.nx + x
        }

        /** Where a box's feet go to sit in the middle of a cell. */
        private fun pointOf(
            grid: Grid,
            node: Int,
        ) = Vec3(
            grid.x0 + node % grid.nx + 0.5,
            grid.y0 + node / (grid.nx * grid.nz) + (1.0 - HEIGHT) / 2,
            grid.z0 + (node / grid.nx) % grid.nz + 0.5,
        )

        private fun touch(
            node: Int,
            cost: Float,
            from: Int,
        ) {
            stamp[node] = round
            g[node] = cost
            parent[node] = from
        }

        private fun push(
            node: Int,
            key: Float,
        ) {
            if (heapSize == heapNodes.size) {
                heapNodes = heapNodes.copyOf(heapSize * 2)
                heapKeys = heapKeys.copyOf(heapSize * 2)
            }
            var i = heapSize++
            while (i > 0) {
                val up = (i - 1) / 2
                if (heapKeys[up] <= key) break
                heapNodes[i] = heapNodes[up]
                heapKeys[i] = heapKeys[up]
                i = up
            }
            heapNodes[i] = node
            heapKeys[i] = key
        }

        private fun pop(): Int {
            val top = heapNodes[0]
            val lastNode = heapNodes[--heapSize]
            val lastKey = heapKeys[heapSize]
            var i = 0
            while (true) {
                var child = 2 * i + 1
                if (child >= heapSize) break
                if (child + 1 < heapSize && heapKeys[child + 1] < heapKeys[child]) child++
                if (heapKeys[child] >= lastKey) break
                heapNodes[i] = heapNodes[child]
                heapKeys[i] = heapKeys[child]
                i = child
            }
            if (heapSize > 0) {
                heapNodes[i] = lastNode
                heapKeys[i] = lastKey
            }
            return top
        }
    }

    /** A step to a neighbouring cell, its length, and the cells it cuts past that must be open too. */
    private class Move(
        val dx: Int,
        val dy: Int,
        val dz: Int,
    ) {
        val length = sqrt((dx * dx + dy * dy + dz * dz).toFloat())
        val corners: List<Triple<Int, Int, Int>> =
            listOf(Triple(dx, 0, 0), Triple(0, dy, 0), Triple(0, 0, dz), Triple(dx, dy, 0), Triple(dx, 0, dz), Triple(0, dy, dz))
                .filter { (a, b, c) -> (a != 0 || b != 0 || c != 0) && (a != dx || b != dy || c != dz) }
                .distinct()
    }

    companion object {
        private val MOVES =
            (-1..1).flatMap { dx -> (-1..1).flatMap { dy -> (-1..1).map { dz -> Triple(dx, dy, dz) } } }
                .filter { it != Triple(0, 0, 0) }
                .map { (dx, dy, dz) -> Move(dx, dy, dz) }
        private val FACES = MOVES.filter { abs(it.dx) + abs(it.dy) + abs(it.dz) == 1 }

        private val worker: ExecutorService by lazy {
            Executors.newSingleThreadExecutor { task ->
                Thread(task, "Delicate flight route").apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY
                }
            }
        }

        /** A route through [grid] from [from] to [goal] (feet positions), searched on this thread: for tests. */
        internal fun searchNow(
            grid: Grid,
            from: Vec3,
            goal: Vec3,
            avoidLiquids: Boolean = true,
        ): Plan? = Search.run(grid, from, goal, 0, avoidLiquids)

        /** The grid's largest size across (x and z) and up; [PAD] cells are kept round both ends. */
        private const val MAX_ACROSS = 96
        private const val MAX_UP = 64
        private const val PAD = 12

        /** Ask again this often while following, and when the goal has moved this far; give up on one this old. */
        private const val REPLAN_TICKS = 5
        private const val MOVED_FAR = 8.0
        private const val STALE_TICKS = 40

        /** Box enlargement for "in clear view": a little under the look-ahead's, so a route can use a 2-block gap. */
        private const val VIEW_MARGIN = 0.2

        /** A cell beside a wall costs this much more to cross. */
        private const val NEAR_WALL = 3f

        /** A* leans this much toward the goal: faster, and the pulled-tight path comes out the same. */
        private const val WEIGHT = 1.3f
        private const val MAX_EXPANDED = 250_000
        private const val HEAP_START = 1 shl 14

        /** How far (cells) a closed goal looks for an open one. */
        private const val SNAP_CELLS = 3

        /** Cells over water or lava that are closed, as the look-ahead keeps that margin. */
        private const val LIQUID_CELLS = 2

        private const val HALF_WIDTH = 0.3
        private const val HEIGHT = 0.6
        private const val CELL_LIFT = 0.3
        private const val SQRT2 = 1.4142135f
        private const val SQRT3 = 1.7320508f
    }
}
