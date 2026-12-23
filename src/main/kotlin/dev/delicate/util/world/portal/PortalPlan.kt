package dev.delicate.util.world.portal

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.Vec3

/** Where a portal goes: [base] is its bottom corner, it runs along [right], and you stand on its [front]. */
class PortalPlan(
    val base: BlockPos,
    val right: Direction,
    val front: Direction,
    val inner: Int,
    val tall: Int,
    withCorners: Boolean,
) {
    /** Bottom row first, so every block has the one under it to go on. */
    val frame = ArrayList<BlockPos>()
    val interior = ArrayList<BlockPos>()

    /** The bottom row of the inside, where the fire goes. */
    val floor = ArrayList<BlockPos>()

    private val frameCells = HashSet<BlockPos>()
    private val interiorCells = HashSet<BlockPos>()

    /** Where the top corners rest. Strict direction can't click that from an eye below it. */
    val topSupport: Double get() = (base.y + tall + 1).toDouble()

    val centre: Vec3

    init {
        for (j in 0..tall + 1) {
            for (i in 0..inner + 1) {
                val side = i == 0 || i == inner + 1
                val end = j == 0 || j == tall + 1
                val pos = at(i, j)

                when {
                    side && end -> if (withCorners) frame.add(pos)

                    side || end -> frame.add(pos)

                    else -> {
                        interior.add(pos)
                        if (j == 1) floor.add(pos)
                    }
                }
            }
        }

        frameCells.addAll(frame)
        interiorCells.addAll(interior)
        centre = Vec3.atCenterOf(base).add(right.unitVec3.scale((inner + 1) / 2.0)).add(0.0, (tall + 1) / 2.0, 0.0)
    }

    fun at(
        i: Int,
        j: Int,
    ): BlockPos = base.relative(right, i).above(j)

    fun isFrame(pos: BlockPos): Boolean = pos in frameCells

    fun isInterior(pos: BlockPos): Boolean = pos in interiorCells
}
