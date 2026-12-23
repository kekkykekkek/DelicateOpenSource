package dev.delicate.util.world.wither

import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.NcpModel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/** How one cell goes in: against [support]'s [face], or clicked into mid-air when [support] is null. */
class WitherStep(
    val cell: BlockPos,
    val support: BlockPos?,
    val face: Direction?,
) {
    val air: Boolean get() = support == null
}

/**
 * The cells still to place, each with something to go against, skulls last. [probe] is a mid-air block that goes out
 * alone first while the server hasn't yet kept one, so a refusal leaves nothing behind.
 */
class WitherPlan(
    val steps: List<WitherStep>,
    val probe: BlockPos? = null,
) {
    val airClicks: Int = steps.count { it.air }
}

/** Why a spot can't take a wither, the most useful to hear last. */
enum class WitherFail {
    /** A cell is taken or outside the world, or a gap beside the base isn't plain air. */
    SPACE,

    /** A cell is past Range or your reach, or inside Min Range. */
    REACH,

    /** It could be built, but AutoNameTag couldn't reach the wither there. */
    TAG,

    /** Strict direction hides every face a block could go on. */
    FACE,

    /** Nothing to build against, and AirPlace can't place in mid-air. */
    SUPPORT,

    /** Grass, flowers, snow or water in a gap beside the base, which vanilla wants as plain air. */
    GAP,
}

/** What the planner works with: your reach, the server's rules and the world as this tick sees it. */
class WitherRules(
    /** How close to your eyes every cell still to place has to be. */
    val range: Double,
    val minRange: Double,
    /** How close the block clicked to place one has to be, and the point the click aims at. */
    val clickReach: Double,
    /** AirPlace can click into mid-air on this server. */
    val airOk: Boolean,
    /** The server has kept a block clicked into mid-air, so a plan needn't send one out alone first. */
    val airProven: Boolean,
    val strict: Boolean,
    val ncp: Boolean,
    /** Cells clicked whose answer hasn't come back: they count as placed, neither free nor in the way. */
    val inFlight: (BlockPos) -> Boolean,
    /** Boxes of entities no block can be placed into, your own included. */
    val blockers: List<AABB>,
    /** Whether AutoNameTag reaches a wither in this box; null when it won't name this one. */
    val tagReach: ((AABB) -> Boolean)?,
    /** How far a wither built in mid-air may have sunk by the time AutoNameTag gets to it. */
    val sink: Double,
    /** The block at a position, from a cache while scanning. */
    val state: (BlockPos) -> BlockState,
) {
    companion object {
        /**
         * This tick's rules from where [player] stands. [range] and [minRange] bound the cells still to place; [margin]
         * keeps a new spot a little inside every limit; [tagRange] is AutoNameTag's reach, or null when it won't name
         * the wither; [cached] reads blocks through a cache, for a scan.
         */
        fun at(
            level: Level,
            player: LocalPlayer,
            range: Double,
            minRange: Double,
            margin: Double,
            airOk: Boolean,
            airProven: Boolean,
            inFlight: (BlockPos) -> Boolean,
            tagRange: Double?,
            sinkTicks: Int,
            cached: Boolean,
        ): WitherRules {
            val reach = WitherSite.clickReach(player)
            val eye = player.eyePosition
            val blockers =
                level
                    .getEntities(null as Entity?, AABB(eye, eye).inflate(reach + REGION_SPARE)) { !it.isRemoved && it.blocksBuilding }
                    .map { it.boundingBox }
            val tag = tagRange?.minus(margin)
            val cache = HashMap<Long, BlockState>()
            return WitherRules(
                range = minOf(range, reach) - margin,
                minRange = minRange,
                clickReach = reach - margin,
                airOk = airOk,
                airProven = airProven,
                strict = AntiCheatConfig.strictDirection,
                ncp = AntiCheatConfig.ncp,
                inFlight = inFlight,
                blockers = blockers,
                tagReach = tag?.let { r -> { box: AABB -> box.distanceToSqr(eye) < r * r } },
                sink = WitherLayout.sinkAfter(sinkTicks),
                state = if (cached) { pos -> cache.getOrPut(pos.asLong()) { level.getBlockState(pos) } } else level::getBlockState,
            )
        }

        /** How far past the reach entities are gathered, since one standing there can still reach into a cell. */
        private const val REGION_SPARE = 3.5
    }
}

/** Whether a [WitherLayout] can be built from where you stand, and in what order. */
object WitherPlanner {
    class Outcome(
        /** The order to build in. Also set with [WitherFail.TAG], so a spot AutoNameTag can't reach can still be ranked. */
        val plan: WitherPlan?,
        val fail: WitherFail?,
    )

    fun isBody(state: BlockState): Boolean = state.`is`(BlockTags.WITHER_SUMMON_BASE_BLOCKS)

    fun isHead(state: BlockState): Boolean = state.`is`(Blocks.WITHER_SKELETON_SKULL) || state.`is`(Blocks.WITHER_SKELETON_WALL_SKULL)

    /** Whether [state] is what [layout] wants at [pos]. */
    fun holds(
        layout: WitherLayout,
        pos: BlockPos,
        state: BlockState,
    ): Boolean = if (layout.isHead(pos)) isHead(state) else isBody(state)

    /** Something a block can be clicked against, as BlockPlacer.resolve takes it. */
    fun isSolid(state: BlockState): Boolean = !state.isAir && !state.canBeReplaced() && state.fluidState.isEmpty

    /**
     * Grim's `PositionPlace`, on the bigger of the block's collision and outline boxes. Grim measures soul sand as a
     * whole block, so its top needs your eyes a full block above its base.
     */
    fun faceVisible(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
        face: Direction,
        state: BlockState,
    ): Boolean {
        val collision = state.getCollisionShape(level, pos)
        val outline = state.getShape(level, pos)
        val box =
            when {
                collision.isEmpty && outline.isEmpty -> AABB(pos)
                collision.isEmpty -> outline.bounds().move(pos)
                outline.isEmpty -> collision.bounds().move(pos)
                else -> collision.bounds().minmax(outline.bounds()).move(pos)
            }
        // A little inside the line, so a small step between planning a click and sending it can't cross it.
        return when (face) {
            Direction.UP -> player.eyeY >= box.maxY + FACE_MARGIN
            Direction.DOWN -> player.eyeY <= box.minY - FACE_MARGIN
            Direction.NORTH -> player.z <= box.minZ - FACE_MARGIN
            Direction.SOUTH -> player.z >= box.maxZ + FACE_MARGIN
            Direction.WEST -> player.x <= box.minX - FACE_MARGIN
            Direction.EAST -> player.x >= box.maxX + FACE_MARGIN
        }
    }

    /** The order to build [layout] in from here, or why it can't be. */
    fun plan(
        level: Level,
        player: LocalPlayer,
        layout: WitherLayout,
        rules: WitherRules,
    ): Outcome {
        for (gap in layout.gaps) {
            if (!level.isLoaded(gap)) return Outcome(null, WitherFail.SPACE)
            val state = rules.state(gap)
            if (!state.isAir) return Outcome(null, if (state.canBeReplaced()) WitherFail.GAP else WitherFail.SPACE)
        }

        val eye = player.eyePosition
        val rangeSq = rules.range * rules.range
        val minSq = rules.minRange * rules.minRange
        val placed = HashSet<BlockPos>(8)
        val body = ArrayList<BlockPos>(4)
        val heads = ArrayList<BlockPos>(3)

        for (cell in layout.cells) {
            if (!level.isLoaded(cell) || level.isOutsideBuildHeight(cell) || !level.worldBorder.isWithinBounds(cell)) {
                return Outcome(null, WitherFail.SPACE)
            }

            val state = rules.state(cell)
            if (holds(layout, cell, state) || rules.inFlight(cell)) {
                placed.add(cell)
                continue
            }
            if (!free(state) || rules.blockers.any { it.intersects(layout.blockBox(cell)) }) return Outcome(null, WitherFail.SPACE)

            // Only a block still to place has to be in reach; one already standing can be any distance off.
            val distSq = AABB(cell).distanceToSqr(eye)
            if (distSq > rangeSq || distSq < minSq) return Outcome(null, WitherFail.REACH)
            (if (layout.isHead(cell)) heads else body).add(cell)
        }

        // Only a skull placed last calls the wither, so a body with every skull already on can't be woken from here.
        if (heads.isEmpty()) return Outcome(null, WitherFail.SPACE)

        val search = Search(level, player, layout, rules)
        val bodySteps = search.order(body, placed) ?: return Outcome(null, search.fail())
        placed.addAll(body)
        val headSteps = search.order(heads, placed) ?: return Outcome(null, search.fail())
        val plan = probeFirst(bodySteps + headSteps, rules) ?: return Outcome(null, WitherFail.SUPPORT)

        val tagReach = rules.tagReach ?: return Outcome(plan, null)
        // The wither drops onto the floor under it, or sinks while it waits to break out with none, and has to stay in reach.
        val drop = if (isSolid(rules.state(layout.base.below()))) LAND else rules.sink
        if (!tagReach(layout.witherBox()) || !tagReach(layout.witherBox(drop))) return Outcome(plan, WitherFail.TAG)
        return Outcome(plan, null)
    }

    /**
     * While the server hasn't kept a mid-air block yet, one goes out alone first, so a refusal strands nothing. Not the
     * last skull, which has to go last; null when that is the only one in mid-air.
     */
    private fun probeFirst(
        steps: List<WitherStep>,
        rules: WitherRules,
    ): WitherPlan? {
        if (rules.airProven || steps.none { it.air }) return WitherPlan(steps)
        val probe = steps.dropLast(1).firstOrNull { it.air } ?: return null
        return WitherPlan(listOf(probe) + (steps - probe), probe.cell)
    }

    /** Replaceable by a placed block. A snow layer only is when it is one layer deep. */
    private fun free(state: BlockState): Boolean {
        if (!state.canBeReplaced()) return false
        return state.block !is SnowLayerBlock || state.getValue(SnowLayerBlock.LAYERS) == 1
    }

    private class Search(
        val level: Level,
        val player: LocalPlayer,
        val layout: WitherLayout,
        val rules: WitherRules,
    ) {
        private val eye = player.eyePosition
        private val clickSq = rules.clickReach * rules.clickReach

        /** A support was in reach but strict direction hid its face. */
        private var hidden = false

        fun fail(): WitherFail = if (hidden) WitherFail.FACE else WitherFail.SUPPORT

        /** The order for [todo] on top of [placed] with the fewest mid-air clicks, or null when there is none. */
        fun order(
            todo: List<BlockPos>,
            placed: Set<BlockPos>,
        ): List<WitherStep>? {
            val solid = HashSet(placed)
            val left = ArrayList(todo)
            val steps = ArrayList<WitherStep>(todo.size)

            // Each block placed is one more thing to build against and never takes one away, so take them as they come.
            var progress = true
            while (progress && left.isNotEmpty()) {
                progress = false
                val iterator = left.iterator()
                while (iterator.hasNext()) {
                    val cell = iterator.next()
                    val step = supported(cell, solid) ?: continue
                    steps.add(step)
                    solid.add(cell)
                    iterator.remove()
                    progress = true
                }
            }
            if (left.isEmpty()) return steps
            if (!rules.airOk || rules.ncp) return null

            // Stuck: one cell goes into mid-air. Try each and keep the order that needs the fewest such clicks.
            var best: List<WitherStep>? = null
            var bestAir = Int.MAX_VALUE
            for (cell in left) {
                if (!airClickable(cell)) continue
                val rest = order(left - cell, solid + cell) ?: continue
                val air = 1 + rest.count { it.air }
                if (air >= bestAir) continue
                best = steps + WitherStep(cell, null, null) + rest
                bestAir = air
            }
            return best
        }

        /** The click that puts [cell] against something in [solid] or already standing, nearest the eye first, as BlockPlacer.resolve picks. */
        private fun supported(
            cell: BlockPos,
            solid: Set<BlockPos>,
        ): WitherStep? {
            var best: WitherStep? = null
            var bestDist = Double.MAX_VALUE

            for (direction in Direction.entries) {
                val support = cell.relative(direction)
                if (support == layout.gaps[0] || support == layout.gaps[1]) continue

                val planned = support in solid
                val state = if (planned) plannedState(support) else rules.state(support).takeIf(::isSolid) ?: continue
                if (AABB(support).distanceToSqr(eye) > clickSq) continue

                val face = direction.opposite
                val dist = Vec3.atCenterOf(support).add(face.unitVec3.scale(0.5)).distanceTo(eye)
                if (dist > rules.clickReach) continue
                if (rules.strict && !faceVisible(level, player, support, face, state)) {
                    hidden = true
                    continue
                }
                if (rules.ncp && !planned && !NcpModel.blockVisible(level, player, support)) continue

                if (dist < bestDist) {
                    best = WitherStep(cell, support, face)
                    bestDist = dist
                }
            }
            return best
        }

        /** What a cell of the layout will hold: what stands there if it is right, else soul sand or a standing skull. */
        private fun plannedState(pos: BlockPos): BlockState {
            val real = rules.state(pos)
            if (holds(layout, pos, real)) return real
            return if (layout.isHead(pos)) Blocks.WITHER_SKELETON_SKULL.defaultBlockState() else Blocks.SOUL_SAND.defaultBlockState()
        }

        /** Whether [cell] can be clicked into mid-air from here: in reach and, under strict direction, with a face toward the eye. */
        private fun airClickable(cell: BlockPos): Boolean {
            if (AABB(cell).distanceToSqr(eye) > clickSq) return false
            // A mid-air click wants the whole cell clear of anyone, as BlockPlacer does, not only the block's own box.
            if (rules.blockers.any { it.intersects(AABB(cell)) }) return false
            if (!rules.strict) return true
            val air = Blocks.AIR.defaultBlockState()
            return Direction.entries.any { faceVisible(level, player, cell, it, air) }
        }
    }

    /** How far a wither built on a floor drops before it stands on it. */
    private const val LAND = 0.55

    /** How far inside a face's line the eye has to be for strict direction. */
    private const val FACE_MARGIN = 0.05
}
