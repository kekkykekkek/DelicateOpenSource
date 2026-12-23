package dev.delicate.util.player

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Look-ahead safety for a glide steered by setting its velocity every tick (ElytraFly in Control or Packet mode).
 *
 * Sweeps the player's box, slightly enlarged, along this tick's move in half-block steps, and this tick's own step the
 * way the game moves a box, which can clip a corner the straight line misses. When that meets a block, water or lava it
 * turns to the nearest clear move and keeps to that side for a few ticks. Water and lava also need a few blocks of
 * height, as touching them ends the glide.
 *
 * One instance per user. Client thread only, apart from [sweep] over [Cells] that another thread may read.
 */
class FlightClearance {
    /** The side the last turn went to, held for [keep] more ticks: [LEFT], [RIGHT], [OVER] or 0. */
    private var side = 0
    private var keep = 0

    /** Heading of the last move that went anywhere across, for a move straight up or down. */
    private var lastYaw = 0.0

    /** Whether the last [steer] turned off the move it was given. */
    var turned = false
        private set

    /** Whether the move the last [steer] was given ran into something within its look-ahead (turned off it or not). */
    var blockedAhead = false
        private set

    /** Forgets the side it kept to: call for a new target or a new flight. */
    fun reset() {
        side = 0
        keep = 0
        turned = false
    }

    /**
     * This tick's move in place of [move] (blocks a tick, within [horizontal] and [vertical]): [move] itself, the same
     * object, when flying it on for [ahead] blocks stays clear; otherwise the nearest clear move; otherwise the one
     * clear the longest; otherwise a stop.
     *
     * - [liquidMargin]: blocks to stay above water and lava; 0 only keeps out of them.
     * - [tilt]: off keeps [move]'s own climb or dive, so only the heading changes.
     * - [closeIn]: the last blocks of [move]'s own way that may pass just off touching, as a dive onto a target beside
     *   a wall must.
     * - [passNarrow]: a dive blocked only by small floating clumps passes beside them instead of pulling up.
     * - [keepHeading]: tries climbs and dives on the same heading before any turn, as a charge's ray uses the previous
     *   tick's yaw.
     * - [pullUpTicks]: a dive pulls up only once the obstacle is this close; further off it eases onto the nearest
     *   clear move.
     */
    fun steer(
        player: LocalPlayer,
        move: Vec3,
        horizontal: Double,
        vertical: Double,
        ahead: Double,
        liquidMargin: Double = LIQUID_MARGIN,
        tilt: Boolean = true,
        closeIn: Double = 0.0,
        passNarrow: Boolean = false,
        keepHeading: Boolean = false,
        pullUpTicks: Double = Double.POSITIVE_INFINITY,
    ): Vec3 = steer(LevelCells(player.level()), player.boundingBox, move, horizontal, vertical, ahead, liquidMargin, tilt, closeIn, passNarrow, keepHeading, pullUpTicks)

    /** [steer] for a box at [box] in [cells]. */
    fun steer(
        cells: Cells,
        box: AABB,
        move: Vec3,
        horizontal: Double,
        vertical: Double,
        ahead: Double,
        liquidMargin: Double = LIQUID_MARGIN,
        tilt: Boolean = true,
        closeIn: Double = 0.0,
        passNarrow: Boolean = false,
        keepHeading: Boolean = false,
        pullUpTicks: Double = Double.POSITIVE_INFINITY,
    ): Vec3 {
        turned = false
        blockedAhead = false
        if (keep > 0) keep-- else side = 0
        val speed = move.length()
        if (speed < MIN_SPEED) return move
        val flat = sqrt(move.x * move.x + move.z * move.z)
        if (flat > MIN_SPEED) lastYaw = atan2(-move.x, move.z)

        // Already brushing a wall or just over water: judge from here, so only moves that get closer count against it.
        val margin: Double
        val liquid: Double
        val fits = MARGINS.firstOrNull { !blocked(cells, box, it, 0.0) }
        if (fits != null) {
            margin = fits
            liquid = liquidRoom(cells, box, margin, liquidMargin)
        } else {
            // Already in water or lava (the glide is over anyway): only the blocks are left to steer by.
            margin = MARGINS.firstOrNull { !blocked(cells, box, it, NO_LIQUID) } ?: return move
            liquid = NO_LIQUID
        }
        val ticks = (ahead / speed).coerceIn(MIN_TICKS, MAX_TICKS)
        val stepMargin = min(margin, STEP_MARGIN)
        val budget = intArrayOf(MAX_SAMPLES)
        val wantedRun = if (stepClear(cells, box, move, stepMargin, liquid)) sweepWanted(cells, box, move.scale(ticks), margin, stepMargin, liquid, budget, closeIn) else 0.0
        if (wantedRun >= 1.0) return move

        blockedAhead = true
        // A dive the ground would stop, with level flight clear, pulls up rather than skims along it. Water and lava
        // are left to the turns, which level off above.
        if (tilt && move.y < -EPSILON && wantedRun * ticks < pullUpTicks) {
            val groundBelow =
                !(stepClear(cells, box, move, stepMargin, NO_LIQUID) && run(cells, box, move.scale(ticks), margin, NO_LIQUID, budget) >= 1.0) &&
                    !(passNarrow && straysInWay(cells, box, move, ticks, margin, stepMargin))
            val level = Vec3(move.x, 0.0, move.z)
            val pullUp = Vec3(move.x, vertical, move.z)
            if (groundBelow && clearFor(cells, box, level, ticks, margin, stepMargin, liquid, budget) && clearFor(cells, box, pullUp, ticks, margin, stepMargin, liquid, budget)) {
                return choose(Candidate(pullUp, 0.0, true, 0.0, 0.0))
            }
        }
        val wantedTicks = wantedRun * ticks
        // Turning back comes last: along a tunnel or a gap the way ahead that lasts a while beats the way out behind.
        var safeNear: Candidate? = null
        var safe: Candidate? = null
        var longest: Candidate? = null
        var longestRun = 0.0
        var turningBack = false
        for (candidate in candidates(move, flat, horizontal, vertical, tilt, keepHeading)) {
            // Out of time for this tick: go with the best found so far.
            if (budget[0] <= 0) break
            if (!stepClear(cells, box, candidate.move, stepMargin, liquid)) continue
            if (candidate.angle > NEAR_TURN && !turningBack) {
                turningBack = true
                if (wantedTicks >= SAFE_TICKS) return move
                safeNear?.let { return choose(it) }
            }
            val run = run(cells, box, candidate.move.scale(ticks), margin, liquid, budget)
            if (run >= 1.0) return choose(candidate)
            val clearTicks = run * ticks
            if (clearTicks >= SAFE_TICKS) {
                if (safeNear == null && candidate.angle <= NEAR_TURN) safeNear = candidate
                if (safe == null) safe = candidate
            }
            if (clearTicks > longestRun + EPSILON) {
                longest = candidate
                longestRun = clearTicks
            }
        }
        // Nothing clear all the way: the move itself if it lasts a few ticks, else the nearest turn that does, else
        // whatever lasts longest, else a stop.
        if (wantedTicks >= SAFE_TICKS || (safe == null && wantedTicks >= MIN_RUN_TICKS && wantedTicks >= longestRun)) return move
        val pick = safeNear ?: safe ?: longest?.takeIf { longestRun >= MIN_RUN_TICKS }
        turned = true
        return pick?.let { choose(it) } ?: Vec3.ZERO
    }

    private fun choose(candidate: Candidate): Vec3 {
        turned = true
        val turnSide =
            when {
                candidate.yawOffset > 0.0 -> RIGHT
                candidate.yawOffset < 0.0 -> LEFT
                candidate.rises -> OVER
                else -> 0
            }
        if (turnSide != 0) {
            side = turnSide
            keep = KEEP_TICKS
        }
        return candidate.move
    }

    private class Candidate(
        val move: Vec3,
        val yawOffset: Double,
        val rises: Boolean,
        /** Degrees off the move wanted; and that plus a cost for turning back across the kept side. */
        val angle: Double,
        val score: Double,
        /** Keeps the move's own heading and speed across, only climbing or diving otherwise. */
        val sameHeading: Boolean = false,
    )

    /**
     * Moves to try instead of [move], nearest first: its heading turned up to all the way round, each with its own
     * slope and (with [tilt]) level, full climb and full dive; and straight up. Turning back across the kept side costs
     * extra. With [keepHeading] the move's own heading comes first.
     */
    private fun candidates(
        move: Vec3,
        flat: Double,
        horizontal: Double,
        vertical: Double,
        tilt: Boolean,
        keepHeading: Boolean,
    ): List<Candidate> {
        // A move straight up or down still needs some speed across to turn anywhere; any other keeps its own.
        val across = if (flat > MIN_SPEED) flat else horizontal * MIN_ACROSS
        val rises =
            if (!tilt) {
                listOf(move.y)
            } else {
                listOf(move.y, move.y + vertical * HALF, move.y - vertical * HALF, 0.0, vertical, -vertical)
                    .map { it.coerceIn(-vertical, vertical) }
                    .fold(ArrayList<Double>()) { kept, y -> kept.apply { if (none { abs(it - y) < SAME_RISE }) add(y) } }
            }
        val out = ArrayList<Candidate>(YAW_OFFSETS.size * rises.size + 1)
        for (offset in YAW_OFFSETS) {
            val yaw = lastYaw + Math.toRadians(offset)
            val x = -sin(yaw) * across
            val z = cos(yaw) * across
            for (y in rises) {
                if (offset == 0.0 && y == move.y && across == flat) continue
                val candidate = Vec3(x, y, z)
                if (candidate.lengthSqr() < MIN_SPEED * MIN_SPEED) continue
                out += Candidate(candidate, offset, y > move.y + EPSILON, angle(candidate, move), score(candidate, move, offset, y), offset == 0.0 && across == flat)
            }
        }
        if (tilt && vertical > MIN_SPEED) {
            val up = Vec3(0.0, vertical, 0.0)
            out += Candidate(up, 0.0, true, angle(up, move), score(up, move, 0.0, vertical))
        }
        // Every turn up to square off comes before any turning back; the kept side orders them within each.
        out.sortWith(compareBy<Candidate>({ it.angle > NEAR_TURN }, { keepHeading && !it.sameHeading }, { it.score }))
        return out
    }

    private fun angle(
        candidate: Vec3,
        move: Vec3,
    ) = Math.toDegrees(acos((candidate.dot(move) / (candidate.length() * move.length())).coerceIn(-1.0, 1.0)))

    private fun score(
        candidate: Vec3,
        move: Vec3,
        yawOffset: Double,
        rise: Double,
    ): Double {
        val angle = angle(candidate, move)
        val back =
            when {
                side == LEFT || side == RIGHT -> yawOffset != 0.0 && sign(yawOffset).toInt() != side
                side == OVER -> rise < move.y - EPSILON
                else -> false
            }
        // Ties go upward.
        return angle + (if (back) SIDE_PENALTY else 0.0) - rise * UP_TIE
    }

    /** What a cell holds: [SOLID], [LIQUID], both, or neither (0). */
    fun interface Cells {
        fun at(
            x: Int,
            y: Int,
            z: Int,
        ): Int
    }

    /**
     * A level's cells, remembered for this object's lifetime (one tick or check). Solid: anything that collides, plus
     * cobwebs and powder snow. Liquid: water or lava, waterlogged blocks included. Unloaded chunks count as air, as in
     * the game's own collision.
     */
    class LevelCells(
        private val level: Level,
    ) : Cells {
        private val known = Long2ByteOpenHashMap().apply { defaultReturnValue(UNKNOWN) }
        private val cursor = BlockPos.MutableBlockPos()

        override fun at(
            x: Int,
            y: Int,
            z: Int,
        ): Int {
            if (y < level.minY || y > level.maxY) return 0
            val key = BlockPos.asLong(x, y, z)
            val held = known.get(key)
            if (held != UNKNOWN) return held.toInt()
            val cell = read(x, y, z)
            known.put(key, cell.toByte())
            return cell
        }

        private fun read(
            x: Int,
            y: Int,
            z: Int,
        ): Int {
            if (!level.chunkSource.hasChunk(x shr 4, z shr 4)) return 0
            val state = level.getBlockState(cursor.set(x, y, z))
            return if (state.isAir) 0 else cellOf(level, state, cursor)
        }
    }

    companion object {
        const val SOLID = 1
        const val LIQUID = 2

        /** Blocks a cruising glide keeps above water and lava. */
        const val LIQUID_MARGIN = 2.0

        /** Blocks the box is enlarged by on every side for the check. */
        const val BOX_MARGIN = 0.4

        /** Pass as a liquid margin to ignore water and lava altogether. */
        const val NO_LIQUID = -1.0

        /**
         * How much (0 to 1) of [offset] a box starting at [box], enlarged by [margin], can fly straight before it
         * touches a solid cell or comes within [liquidMargin] above liquid ([NO_LIQUID] ignores it). 1 when it all
         * stays clear.
         */
        fun sweep(
            cells: Cells,
            box: AABB,
            offset: Vec3,
            margin: Double = BOX_MARGIN,
            liquidMargin: Double = LIQUID_MARGIN,
        ): Double = run(cells, box, offset, margin, liquidMargin, intArrayOf(Int.MAX_VALUE))

        /** Whether [move] (a tick's) is clear for its step and on for [ticks] ticks, out of [budget]. */
        private fun clearFor(
            cells: Cells,
            box: AABB,
            move: Vec3,
            ticks: Double,
            margin: Double,
            stepMargin: Double,
            liquidMargin: Double,
            budget: IntArray,
        ): Boolean = stepClear(cells, box, move, stepMargin, liquidMargin) && run(cells, box, move.scale(ticks), margin, liquidMargin, budget) >= 1.0

        /**
         * Whether what first stops [move] (flown for [ticks] ticks from [box] enlarged by [margin], its own step by
         * [stepMargin]) is only floating blocks: every solid block met belongs to a clump of at most [STRAY_BLOCKS].
         */
        private fun straysInWay(
            cells: Cells,
            box: AABB,
            move: Vec3,
            ticks: Double,
            margin: Double,
            stepMargin: Double,
        ): Boolean {
            val at: AABB
            val grow: Double
            if (!stepClear(cells, box, move, stepMargin, NO_LIQUID)) {
                at = box.expandTowards(move.x, move.y, move.z)
                grow = stepMargin
            } else {
                val offset = move.scale(ticks)
                val steps = max(1, ceil(offset.length() / STEP).toInt())
                val share = (run(cells, box, offset, margin, NO_LIQUID, intArrayOf(Int.MAX_VALUE)) * steps + 1).coerceAtMost(steps.toDouble()) / steps
                at = box.move(offset.x * share, offset.y * share, offset.z * share)
                grow = margin
            }
            var met = false
            for (x in Mth.floor(at.minX - grow)..Mth.floor(at.maxX + grow - EPSILON)) {
                for (y in Mth.floor(at.minY - grow)..Mth.floor(at.maxY + grow - EPSILON)) {
                    for (z in Mth.floor(at.minZ - grow)..Mth.floor(at.maxZ + grow - EPSILON)) {
                        if (cells.at(x, y, z) and SOLID == 0) continue
                        met = true
                        if (clumpSize(cells, x, y, z, STRAY_BLOCKS + 1) > STRAY_BLOCKS) return false
                    }
                }
            }
            return met
        }

        /** How many solid blocks touch the one at [x], [y], [z] side to side, it included, counting no further than [cap]. */
        private fun clumpSize(
            cells: Cells,
            x: Int,
            y: Int,
            z: Int,
            cap: Int,
        ): Int {
            val seen = HashSet<Long>()
            val open = ArrayDeque<Long>()
            BlockPos.asLong(x, y, z).let {
                seen += it
                open += it
            }
            while (open.isNotEmpty() && seen.size < cap) {
                val at = open.removeFirst()
                val ax = BlockPos.getX(at)
                val ay = BlockPos.getY(at)
                val az = BlockPos.getZ(at)
                for ((dx, dy, dz) in NEIGHBOURS) {
                    val next = BlockPos.asLong(ax + dx, ay + dy, az + dz)
                    if (next in seen || cells.at(ax + dx, ay + dy, az + dz) and SOLID == 0) continue
                    seen += next
                    open += next
                    if (seen.size >= cap) break
                }
            }
            return seen.size
        }

        /** [run] for the move wanted: its last [closeIn] blocks with [closeMargin], the rest with [margin]. */
        private fun sweepWanted(
            cells: Cells,
            box: AABB,
            offset: Vec3,
            margin: Double,
            closeMargin: Double,
            liquidMargin: Double,
            budget: IntArray,
            closeIn: Double,
        ): Double {
            val length = offset.length()
            if (closeIn <= 0.0 || length <= EPSILON) return run(cells, box, offset, margin, liquidMargin, budget)
            val far = ((length - closeIn) / length).coerceIn(0.0, 1.0)
            val farRun = if (far > 0.0) run(cells, box, offset.scale(far), margin, liquidMargin, budget) else 1.0
            if (farRun < 1.0) return farRun * far
            return far + (1.0 - far) * run(cells, box.move(offset.scale(far)), offset.scale(1.0 - far), closeMargin, liquidMargin, budget)
        }

        /** [sweep], spending one of [budget]'s samples per step; out of samples, it ends as if blocked there. */
        private fun run(
            cells: Cells,
            box: AABB,
            offset: Vec3,
            margin: Double,
            liquidMargin: Double,
            budget: IntArray,
        ): Double {
            val steps = max(1, ceil(offset.length() / STEP).toInt())
            for (i in 1..steps) {
                if (budget[0]-- <= 0) return (i - 1).toDouble() / steps
                val share = i.toDouble() / steps
                if (blocked(cells, box.move(offset.x * share, offset.y * share, offset.z * share), margin, liquidMargin)) {
                    return (i - 1).toDouble() / steps
                }
            }
            return 1.0
        }

        /**
         * Whether [box] can make one tick's [move] the way the game moves it, enlarged by [margin]: vertically first,
         * then along the longer of x and z, then the shorter. See [sweep] for [liquidMargin].
         */
        fun stepClear(
            cells: Cells,
            box: AABB,
            move: Vec3,
            margin: Double = 0.0,
            liquidMargin: Double = LIQUID_MARGIN,
        ): Boolean {
            var at = box
            for (axis in if (abs(move.x) < abs(move.z)) Y_Z_X else Y_X_Z) {
                val dx = if (axis == 0) move.x else 0.0
                val dy = if (axis == 1) move.y else 0.0
                val dz = if (axis == 2) move.z else 0.0
                if (dx == 0.0 && dy == 0.0 && dz == 0.0) continue
                if (blocked(cells, at.expandTowards(dx, dy, dz), margin, liquidMargin)) return false
                at = at.move(dx, dy, dz)
            }
            return true
        }

        /** Whether a box flying straight from [box] to [box] moved by [offset] stays clear; see [sweep]. */
        fun clear(
            cells: Cells,
            box: AABB,
            offset: Vec3,
            margin: Double = BOX_MARGIN,
            liquidMargin: Double = LIQUID_MARGIN,
        ): Boolean = sweep(cells, box, offset, margin, liquidMargin) >= 1.0

        /** What a block counts as: [SOLID] where it collides or stops a glide dead, [LIQUID] where it holds water or lava. */
        fun cellOf(
            level: Level,
            state: BlockState,
            pos: BlockPos,
        ): Int {
            val stops = state.`is`(Blocks.COBWEB) || state.`is`(Blocks.POWDER_SNOW)
            var cell = if (stops || !state.getCollisionShape(level, pos).isEmpty) SOLID else 0
            if (!state.fluidState.isEmpty) cell = cell or LIQUID
            return cell
        }

        /** Whether no block's collision shape lies on the straight line from [from] to [to] (water and lava do not count). */
        fun lineClear(
            entity: Entity,
            from: Vec3,
            to: Vec3,
        ): Boolean = entity.level().clip(ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity)).type == HitResult.Type.MISS

        /** Whether [box] enlarged by [margin], with [liquidMargin] more below it for liquid, overlaps anything. */
        private fun blocked(
            cells: Cells,
            box: AABB,
            margin: Double,
            liquidMargin: Double,
        ): Boolean {
            val minX = Mth.floor(box.minX - margin)
            val maxX = Mth.floor(box.maxX + margin - EPSILON)
            val minZ = Mth.floor(box.minZ - margin)
            val maxZ = Mth.floor(box.maxZ + margin - EPSILON)
            val solidBottom = Mth.floor(box.minY - margin)
            val bottom = if (liquidMargin > 0.0) Mth.floor(box.minY - margin - liquidMargin) else solidBottom
            val top = Mth.floor(box.maxY + margin - EPSILON)
            for (x in minX..maxX) {
                for (z in minZ..maxZ) {
                    for (y in bottom..top) {
                        val cell = cells.at(x, y, z)
                        if (cell == 0) continue
                        if (cell and LIQUID != 0 && liquidMargin >= 0.0) return true
                        if (cell and SOLID != 0 && y >= solidBottom) return true
                    }
                }
            }
            return false
        }

        /**
         * The liquid margin to judge from where [box] is now: [wanted], or less when liquid is already nearer below, or
         * [NO_LIQUID] when already in it.
         */
        private fun liquidRoom(
            cells: Cells,
            box: AABB,
            margin: Double,
            wanted: Double,
        ): Double {
            if (wanted < 0.0) return NO_LIQUID
            if (blocked(cells, box, margin, 0.0)) return NO_LIQUID
            val bottom = box.minY - margin
            var room = wanted
            for (x in Mth.floor(box.minX - margin)..Mth.floor(box.maxX + margin - EPSILON)) {
                for (z in Mth.floor(box.minZ - margin)..Mth.floor(box.maxZ + margin - EPSILON)) {
                    for (y in Mth.floor(bottom - EPSILON) downTo Mth.floor(bottom - wanted)) {
                        if (cells.at(x, y, z) and LIQUID == 0) continue
                        room = min(room, bottom - (y + 1) - EPSILON)
                        break
                    }
                }
            }
            return room.coerceAtLeast(0.0)
        }

        private const val LEFT = -1
        private const val RIGHT = 1
        private const val OVER = 2

        /** Ticks a turn keeps to its side. */
        private const val KEEP_TICKS = 8

        /** Degrees added to a move that turns back across the kept side. */
        private const val SIDE_PENALTY = 30.0
        private const val UP_TIE = 0.01

        /** Heading turns tried, degrees off the wanted heading, nearest first once scored. */
        private val YAW_OFFSETS = doubleArrayOf(0.0, 10.0, -10.0, 20.0, -20.0, 35.0, -35.0, 50.0, -50.0, 70.0, -70.0, 90.0, -90.0, 120.0, -120.0, 150.0, -150.0, 180.0)

        /** The game's axis orders for a move, by index: 0 x, 1 y, 2 z. */
        private val Y_X_Z = intArrayOf(1, 0, 2)
        private val Y_Z_X = intArrayOf(1, 2, 0)

        /** The most touching blocks that still count as floating on their own: a stray block, a pair, an L, a small bit. */
        private const val STRAY_BLOCKS = 8

        /** The six blocks touching one side to side. */
        private val NEIGHBOURS = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))

        /** Enlargement for this tick's own step: just off touching, as the game moves the box itself. */
        private const val STEP_MARGIN = 0.1

        /** Box enlargements tried, largest first, until one fits where the box is now. */
        private val MARGINS = doubleArrayOf(BOX_MARGIN, BOX_MARGIN / 2, 0.0)

        /** Check sample spacing (blocks): under the box's width, so nothing a block wide slips between samples. */
        private const val STEP = 0.5

        /** Ticks of the move checked: at least one, at most 1.5 s. */
        private const val MIN_TICKS = 1.0
        private const val MAX_TICKS = 30.0

        /** Degrees: a turn further than this off the move wanted counts as turning back. */
        private const val NEAR_TURN = 90.0

        /** Box samples one [steer] may spend; past this it goes with the best move found so far. */
        private const val MAX_SAMPLES = 3000

        /** A move clear this many ticks is taken when none is clear all the way; under [MIN_RUN_TICKS], stop instead. */
        private const val SAFE_TICKS = 3.0
        private const val MIN_RUN_TICKS = 1.0

        /** A turn off a move that goes nowhere across uses at least this share of the top speed across. */
        private const val MIN_ACROSS = 0.5
        private const val HALF = 0.5
        private const val SAME_RISE = 0.05
        private const val MIN_SPEED = 0.05
        private const val UNKNOWN: Byte = -1
        private const val EPSILON = 1.0e-7
    }
}
