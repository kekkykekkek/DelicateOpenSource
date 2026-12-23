package dev.delicate.util.player

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.Vec3

/** Which spots of the layer under the feet a Carpet scaffold fills, and in what order. */
object CarpetFloor {
    /** Every spot of the layer at [floorY] whose box lies within [reach] of [eye], nearest to the player's column first. */
    fun order(
        eye: Vec3,
        floorY: Int,
        reach: Double,
    ): List<BlockPos> {
        val r = reach.toInt() + 1
        val cx = Math.floor(eye.x).toInt()
        val cz = Math.floor(eye.z).toInt()
        val spots = ArrayList<BlockPos>()
        for (x in cx - r..cx + r) {
            for (z in cz - r..cz + r) {
                val pos = BlockPos(x, floorY, z)
                if (distanceSq(eye, pos) <= reach * reach) spots += pos
            }
        }
        return spots.sortedBy { horizontalSq(eye, it) }
    }

    /** The first spot of [order] that [isFree] and that has a neighbour [isSolid] to be placed against, or null when none is left. */
    fun next(
        order: List<BlockPos>,
        isFree: (BlockPos) -> Boolean,
        isSolid: (BlockPos) -> Boolean,
    ): BlockPos? = order.firstOrNull { pos -> isFree(pos) && Direction.entries.any { isSolid(pos.relative(it)) } }

    private fun distanceSq(
        eye: Vec3,
        pos: BlockPos,
    ): Double {
        val dx = eye.x - eye.x.coerceIn(pos.x.toDouble(), pos.x + 1.0)
        val dy = eye.y - eye.y.coerceIn(pos.y.toDouble(), pos.y + 1.0)
        val dz = eye.z - eye.z.coerceIn(pos.z.toDouble(), pos.z + 1.0)
        return dx * dx + dy * dy + dz * dz
    }

    private fun horizontalSq(
        eye: Vec3,
        pos: BlockPos,
    ): Double {
        val dx = eye.x - (pos.x + 0.5)
        val dz = eye.z - (pos.z + 0.5)
        return dx * dx + dz * dz
    }
}
