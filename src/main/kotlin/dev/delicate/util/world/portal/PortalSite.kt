package dev.delicate.util.world.portal

import dev.delicate.util.anticheat.AntiCheatConfig
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.FluidIds
import net.minecraft.world.phys.AABB
import kotlin.math.abs
import kotlin.math.ceil

/** Where a portal can go in front of you, and what the blocks in and around a planned one are. */
object PortalSite {
    /** What the settings ask of the portal and of the spot it goes in. */
    class Wanted(
        val width: Int,
        val height: Int,
        val corners: Boolean,
        val flush: Boolean,
        val distance: Int,
        val findSpot: Boolean,
        val clear: Boolean,
        /** Blocks can go straight into mid-air, so a spot needs no scaffolding or climbing. */
        val airPlace: Boolean,
    )

    /**
     * The spot needing the least work around the one [ahead] of you, facing the way you'd walk through. Null when none
     * fits, with the reason in [why].
     */
    fun choose(
        level: Level,
        player: LocalPlayer,
        ahead: Direction,
        wanted: Wanted,
        why: Array<String?>,
    ): PortalPlan? {
        val right = ahead.clockWise
        val feet = player.blockPosition()
        val half = (wanted.width + 1) / 2
        val sink = if (wanted.flush) 1 else 0

        val forwards = if (wanted.findSpot) SEARCH_FORWARD else ONLY_HERE
        val sides = if (wanted.findSpot) SEARCH_SIDE else ONLY_HERE
        val rises = if (wanted.findSpot) SEARCH_RISE else ONLY_HERE
        val ignored = arrayOfNulls<String>(1)

        var best: PortalPlan? = null
        var bestCost = Double.MAX_VALUE

        for (df in forwards) {
            val d = wanted.distance + df
            if (d < 1) continue

            for (s in sides) {
                for (dy in rises) {
                    val base = feet.relative(ahead, d).relative(right, s - half).above(dy - sink)
                    val candidate = PortalPlan(base, right, ahead.opposite, wanted.width, wanted.height, wanted.corners)

                    // The spot straight ahead is the one worth explaining when nothing fits.
                    val reasons = if (df == 0 && s == 0 && dy == 0) why else ignored
                    val cost = cost(level, player, candidate, wanted, reasons)
                    if (cost.isNaN()) continue

                    val total = cost + abs(df) * FORWARD_COST + abs(s) * SIDE_COST + abs(dy) * RISE_COST
                    if (total < bestCost) {
                        best = candidate
                        bestCost = total
                    }
                }
            }
        }

        return best
    }

    /** How much work a spot is, or NaN with the reason in [why] when it can't work. */
    private fun cost(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
        wanted: Wanted,
        why: Array<String?>,
    ): Double {
        val body = player.boundingBox
        var total = 0.0

        for (pos in plan.frame) {
            if (!inWorld(level, pos, why)) return Double.NaN
            if (body.intersects(AABB(pos))) return reject(why, "You're standing where the frame would go.")

            val state = level.getBlockState(pos)
            val step =
                when {
                    state.`is`(Blocks.OBSIDIAN) -> OBSIDIAN_BONUS

                    state.canBeReplaced() -> PLACE_COST

                    // Dug out, then filled with obsidian.
                    else -> digCost(level, player, pos, state, wanted.clear, why) + PLACE_COST
                }
            if (step.isNaN()) return Double.NaN

            total += step
            if (!player.isWithinBlockInteractionRange(pos, 0.0)) total += FAR_COST
        }

        for (pos in plan.interior) {
            if (!inWorld(level, pos, why)) return Double.NaN

            val state = level.getBlockState(pos)
            if (isOpen(state)) continue

            if (state.canBeReplaced() && !state.fluidState.isEmpty) {
                return reject(why, "The inside of the portal would be full of liquid.")
            }

            val step = digCost(level, player, pos, state, wanted.clear, why)
            if (step.isNaN()) return Double.NaN
            if (touchesLiquid(level, plan, pos)) return reject(why, "Digging out the doorway would let a liquid in.")

            total += step
            if (!player.isWithinBlockInteractionRange(pos, 0.0)) total += FAR_COST
        }

        // Blocks that go into mid-air need no scaffolding or climbing.
        if (wanted.airPlace) return total

        // A bottom row with nothing under it needs scaffolding first.
        for (i in 0..plan.inner + 1) {
            val pos = plan.at(i, 0)
            if (plan.isFrame(pos) && level.getBlockState(pos.below()).canBeReplaced()) total += FLOAT_COST
        }

        if (AntiCheatConfig.strictDirection) {
            val short = plan.topSupport - player.eyeY
            if (short > 0.0) total += ceil(short) * CLIMB_COST
        }

        return total
    }

    private fun digCost(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
        state: BlockState,
        clear: Boolean,
        why: Array<String?>,
    ): Double {
        val hardness = state.getDestroySpeed(level, pos)
        if (hardness < 0f) return reject(why, "${state.block.name.string} is in the way.")
        if (!clear) return reject(why, "Something is in the way, and Clear is off.")
        if (standingOn(player, pos)) return reject(why, "You're standing on a block that would have to be dug out.")

        var cost = DIG_COST + hardness.coerceAtMost(MAX_HARDNESS) / HARDNESS_SCALE
        if (Direction.entries.any { level.getFluidState(pos.relative(it)).`is`(FluidIds.LAVA) }) cost += LAVA_COST
        return cost
    }

    private fun inWorld(
        level: Level,
        pos: BlockPos,
        why: Array<String?>,
    ): Boolean {
        val problem =
            when {
                level.isOutsideBuildHeight(pos) -> "The portal would go past the build limit."
                !level.worldBorder.isWithinBounds(pos) -> "The portal would cross the world border."
                !level.isLoaded(pos) -> "That area isn't loaded."
                else -> return true
            }

        reject(why, problem)
        return false
    }

    private fun reject(
        why: Array<String?>,
        reason: String,
    ): Double {
        if (why[0] == null) why[0] = reason
        return Double.NaN
    }

    /** Whether a liquid sits against [pos] from outside the portal, ready to flow in once it's dug. */
    private fun touchesLiquid(
        level: Level,
        plan: PortalPlan,
        pos: BlockPos,
    ): Boolean = Direction.entries.any {
        val next = pos.relative(it)
        !plan.isFrame(next) && !plan.isInterior(next) && !level.getFluidState(next).isEmpty
    }

    fun standingOn(
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean = pos.y < player.y && AABB(pos).intersects(player.boundingBox.move(0.0, -STAND_PROBE, 0.0))

    fun hasSupport(
        level: Level,
        pos: BlockPos,
    ): Boolean = Direction.entries.any { isSolid(level.getBlockState(pos.relative(it))) }

    /** What the shared placer will click against. */
    fun isSolid(state: BlockState): Boolean = !state.isAir && !state.canBeReplaced() && state.fluidState.isEmpty

    /** What the game counts as open space inside a frame. */
    fun isOpen(state: BlockState): Boolean = state.isAir || state.`is`(BlockTags.FIRE) || state.`is`(Blocks.NETHER_PORTAL)

    fun portalOpen(
        level: Level,
        plan: PortalPlan,
    ): Boolean = plan.interior.any { level.getBlockState(it).`is`(Blocks.NETHER_PORTAL) }

    /** Overlapping a portal block, as the game counts it: touching its side from outside isn't enough. */
    fun inPortal(
        level: Level,
        player: LocalPlayer,
    ): Boolean {
        val box = player.boundingBox.deflate(INSIDE_MARGIN)
        val from = BlockPos.containing(box.minX, box.minY, box.minZ)
        val to = BlockPos.containing(box.maxX, box.maxY, box.maxZ)
        return BlockPos.betweenClosed(from, to).any { level.getBlockState(it).`is`(Blocks.NETHER_PORTAL) && AABB(it).intersects(box) }
    }

    /** How far under your feet counts as what you stand on. */
    private const val STAND_PROBE = 0.5

    /** Vanilla shrinks your box this much before asking which blocks you're inside. */
    private const val INSIDE_MARGIN = 1.0e-5

    // What a spot costs: a block to place, to dig, out of reach, floating, or climbed for.
    private const val PLACE_COST = 1.0
    private const val OBSIDIAN_BONUS = -0.5
    private const val DIG_COST = 1.0
    private const val MAX_HARDNESS = 50f
    private const val HARDNESS_SCALE = 10f
    private const val LAVA_COST = 8.0
    private const val FAR_COST = 3.0
    private const val FLOAT_COST = 2.0
    private const val CLIMB_COST = 3.0

    // And how far it sits from the spot straight ahead.
    private const val FORWARD_COST = 1.0
    private const val SIDE_COST = 0.75
    private const val RISE_COST = 2.0

    private val SEARCH_FORWARD = intArrayOf(0, 1, -1, 2)
    private val SEARCH_SIDE = intArrayOf(0, -1, 1, -2, 2)
    private val SEARCH_RISE = intArrayOf(0, -1, 1, -2, 2)
    private val ONLY_HERE = intArrayOf(0)
}
