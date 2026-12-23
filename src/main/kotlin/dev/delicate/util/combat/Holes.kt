package dev.delicate.util.combat

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState

/** What counts as a hole, in one place. */
object Holes {
    fun isSolid(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        val state = world.getBlockState(pos)
        if (state.isAir) return false
        return !state.getCollisionShape(world, pos).isEmpty
    }

    /** A one-block gap with a floor, walls on all four sides, and room to stand. */
    fun isHole(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (!world.getBlockState(pos).isAir) return false
        if (!world.getBlockState(pos.above()).isAir) return false
        if (!isSolid(world, pos.below())) return false

        for (face in Direction.Plane.HORIZONTAL) {
            if (!isSolid(world, pos.relative(face))) return false
        }

        return true
    }

    /**
     * The other half of the two-block hole [pos] is in, or null: two open cells side by side with floors, walled on the
     * six outer sides.
     */
    fun doublePartner(
        world: Level,
        pos: BlockPos,
    ): BlockPos? {
        if (!standable(world, pos)) return null

        var partner: BlockPos? = null
        for (face in Direction.Plane.HORIZONTAL) {
            val next = pos.relative(face)
            if (isSolid(world, next)) continue
            // A second opening, or one that is not a cell of its own: not a double.
            if (partner != null || !standable(world, next)) return null
            for (side in Direction.Plane.HORIZONTAL) {
                if (side != face.opposite && !isSolid(world, next.relative(side))) return null
            }
            partner = next
        }
        return partner
    }

    /** Open at [pos] and above it, with a floor. */
    private fun standable(
        world: Level,
        pos: BlockPos,
    ): Boolean = world.getBlockState(pos).isAir && world.getBlockState(pos.above()).isAir && isSolid(world, pos.below())

    /** A hole whose floor and walls would all survive the blast. */
    fun isSafe(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (!isHole(world, pos)) return false
        if (!blastResistant(world.getBlockState(pos.below()))) return false

        for (face in Direction.Plane.HORIZONTAL) {
            if (!blastResistant(world.getBlockState(pos.relative(face)))) return false
        }

        return true
    }

    /** The blocks worth hiding behind. */
    fun blastResistant(state: BlockState): Boolean = state.`is`(Blocks.OBSIDIAN) ||
        state.`is`(Blocks.CRYING_OBSIDIAN) ||
        state.`is`(Blocks.BEDROCK) ||
        state.`is`(Blocks.RESPAWN_ANCHOR) ||
        state.`is`(Blocks.NETHERITE_BLOCK) ||
        state.`is`(Blocks.ANCIENT_DEBRIS) ||
        state.`is`(Blocks.REINFORCED_DEEPSLATE) ||
        state.`is`(Blocks.ENDER_CHEST)
}
