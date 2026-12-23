package dev.delicate.util.world.highway

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.Mth

/** Where the highway runs: the axis it was started along, from the block it started on, and the cross-section the settings give it. */
class HighwayCourse(
    private val cfg: HighwaySettings,
) {
    var axis = Direction.NORTH
        private set
    var side = Direction.EAST
        private set
    var floorY = 0
        private set
    var originX = 0
        private set
    var originZ = 0
        private set

    /** Lays the course from where [player] stands, the way they face. */
    fun begin(player: LocalPlayer) {
        axis = Direction.fromYRot(player.yRot.toDouble())
        side = axis.getClockWise()
        floorY = Mth.floor(player.y) - 1
        originX = Mth.floor(player.x)
        originZ = Mth.floor(player.z)
    }

    fun along(
        x: Double,
        z: Double,
    ): Double = (x - originX) * axis.stepX + (z - originZ) * axis.stepZ

    fun lateral(
        x: Double,
        z: Double,
    ): Double = (x - originX) * side.stepX + (z - originZ) * side.stepZ

    fun playerColumn(player: LocalPlayer): Int = Mth.floor(along(player.x, player.z))

    fun lateralMin(): Int = -((cfg.width.value - 1) / 2)

    fun lateralMax(): Int = cfg.width.value / 2

    fun columnBase(d: Int): BlockPos = BlockPos(originX, floorY, originZ).relative(axis, d)

    fun floorCells(
        d: Int,
        out: MutableList<BlockPos>,
    ) {
        val base = columnBase(d)
        for (offset in lateralMin()..lateralMax()) out.add(base.relative(side, offset))
    }

    fun clearCells(
        d: Int,
        out: MutableList<BlockPos>,
    ) {
        val base = columnBase(d)

        for (y in cfg.height.value downTo 1) {
            for (offset in lateralMin()..lateralMax()) out.add(base.relative(side, offset).above(y))
        }
    }

    fun insideColumn(
        d: Int,
        pos: BlockPos,
    ): Boolean {
        if (pos.y < floorY || pos.y > floorY + cfg.height.value) return false

        val dx = pos.x - originX
        val dz = pos.z - originZ
        if (dx * axis.stepX + dz * axis.stepZ != d) return false

        return dx * side.stepX + dz * side.stepZ in lateralMin()..lateralMax()
    }

    fun railingLanes(): IntArray = intArrayOf(lateralMin() - 1, lateralMax() + 1)
}
