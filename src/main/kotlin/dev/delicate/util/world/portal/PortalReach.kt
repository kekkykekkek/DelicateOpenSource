package dev.delicate.util.world.portal

import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.PlacementTarget
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/** What AutoPortal can click from where you stand: aim points in reach, scaffolding back to a frame block, and faces to light from. */
object PortalReach {
    class Spot(
        val target: PlacementTarget,
        /** Steps from the frame block it holds up. */
        val depth: Int,
    )

    /**
     * Whether the point the click aims at is in reach. A block's near edge can be in reach while the middle of its face
     * isn't (Grim `RotationPlace`).
     */
    fun withinReach(
        player: LocalPlayer,
        hit: Vec3,
    ): Boolean = hit.distanceTo(player.eyePosition) <= player.blockInteractionRange() - REACH_MARGIN

    /**
     * The eye height at which the block under [pos] could be clicked, when that's all that stands in the way; null
     * otherwise.
     */
    fun eyeHeightFor(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): Double? {
        if (!AntiCheatConfig.strictDirection) return null

        val below = pos.below()
        val state = level.getBlockState(below)
        if (!PortalSite.isSolid(state)) return null
        if (!player.isWithinBlockInteractionRange(below, 0.0)) return null

        val shape = state.getCollisionShape(level, below)
        val top = below.y + if (shape.isEmpty) 1.0 else shape.bounds().maxY
        return if (player.eyeY < top) top else null
    }

    /**
     * The nearest cell for a throwaway block that leads back to [from] within a few steps, skipping cells the server
     * [refused]. [noteHeight] hears the depth of every cell that only a higher eye could place.
     */
    fun scaffoldSpot(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
        from: BlockPos,
        raytrace: Boolean,
        refused: (BlockPos) -> Boolean,
        noteHeight: (Int) -> Unit,
    ): Spot? {
        val feet = player.blockPosition()

        // Straight down first, then along the frame, then behind it; your side and above come last.
        val order = arrayOf(Direction.DOWN, plan.right, plan.right.opposite, plan.front.opposite, plan.front, Direction.UP)

        // The way each cell was reached, so a spot's chain back to [from] can be checked.
        val cameFrom = HashMap<BlockPos, Direction>()
        cameFrom[from] = Direction.UP
        var frontier = listOf(from)

        for (depth in 1..SCAFFOLD_DEPTH) {
            val next = ArrayList<BlockPos>()

            for (cell in frontier) {
                for (direction in order) {
                    val pos = cell.relative(direction)
                    if (cameFrom.containsKey(pos)) continue
                    cameFrom[pos] = direction
                    if (plan.isFrame(pos) || plan.isInterior(pos)) continue

                    // Your own column stays clear: that's where you'd climb.
                    if (pos.x == feet.x && pos.z == feet.z && pos.y >= feet.y) continue

                    if (!BlockPlacer.canOccupy(level, pos)) continue
                    if (!player.isWithinBlockInteractionRange(pos, 0.0)) continue
                    if (refused(pos)) continue

                    val target = BlockPlacer.resolve(level, player, pos, requireLineOfSight = raytrace)
                    if (target != null && withinReach(player, target.hit) && chainUsable(level, player, pos, from, cameFrom)) {
                        return Spot(target, depth)
                    }

                    if (eyeHeightFor(level, player, pos) != null) noteHeight(depth)
                    next.add(pos)
                }
            }

            frontier = next
        }

        return null
    }

    /**
     * Whether each block from [spot] back to [from] could be clicked to place the next one, with its useful face
     * visible and in reach.
     */
    private fun chainUsable(
        level: Level,
        player: LocalPlayer,
        spot: BlockPos,
        from: BlockPos,
        cameFrom: Map<BlockPos, Direction>,
    ): Boolean {
        var support = spot
        while (support != from) {
            val step = cameFrom[support] ?: return false

            // The face of the support that touches the block it holds up.
            val face = step.opposite
            if (AntiCheatConfig.strictDirection && !BlockPlacer.isFaceVisible(level, player, support, face)) return false
            if (!withinReach(player, Vec3.atCenterOf(support).add(face.unitVec3.scale(0.5)))) return false

            support = support.relative(face)
        }
        return true
    }

    /** A face of the frame that sends fire into one of the [empty] cells of the bottom row. */
    fun fireTarget(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
        empty: List<BlockPos>,
        raytrace: Boolean,
    ): PlacementTarget? {
        val eye = player.eyePosition
        val faces = arrayOf(Direction.UP, plan.right, plan.right.opposite)

        var best: PlacementTarget? = null
        var bestScore = Double.MAX_VALUE

        for (cell in empty) {
            // Fire at your own feet would burn you if the portal didn't open.
            val onYou = player.boundingBox.intersects(AABB(cell))

            for (face in faces) {
                val support = cell.relative(face.opposite)
                if (!level.getBlockState(support).`is`(Blocks.OBSIDIAN)) continue
                if (!player.isWithinBlockInteractionRange(support, 0.0)) continue
                if (AntiCheatConfig.strictDirection && !BlockPlacer.isFaceVisible(level, player, support, face)) continue

                val hit = Vec3.atCenterOf(support).add(face.unitVec3.scale(0.5))
                if (!withinReach(player, hit)) continue
                if (raytrace && !inSight(level, player, support, hit)) continue

                val score = hit.distanceToSqr(eye) + if (onYou) ON_YOU_PENALTY else 0.0
                if (score < bestScore) {
                    bestScore = score
                    best = PlacementTarget(cell, support, face, hit, passable = true)
                }
            }
        }

        return best
    }

    private fun inSight(
        level: Level,
        player: LocalPlayer,
        support: BlockPos,
        hit: Vec3,
    ): Boolean {
        val result =
            level.clip(
                ClipContext(player.eyePosition, hit, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player),
            )
        return result.type != HitResult.Type.BLOCK || result.blockPos == support
    }

    /** How far a throwaway block may be from the frame block it holds up. */
    private const val SCAFFOLD_DEPTH = 3

    private const val ON_YOU_PENALTY = 100.0

    /** Keeps an aim point this far inside reach, against rounding in the rotation the server gets. */
    private const val REACH_MARGIN = 0.05
}
