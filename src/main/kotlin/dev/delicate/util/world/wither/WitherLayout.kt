package dev.delicate.util.world.wither

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/**
 * One wither to build: soul sand on [base], on the cell [up] from it and on either side of that along [row]; wither
 * skulls one cell further up; and empty air either side of [base]. Vanilla accepts any orientation.
 */
class WitherLayout(
    val base: BlockPos,
    val up: Direction,
    val row: Direction,
) {
    /** Soul sand or soul soil: the base, the middle, then the two arms. */
    val body: List<BlockPos>

    /** Wither skulls, the middle one first. */
    val heads: List<BlockPos>

    /** Either side of the base. Vanilla wants plain air there: grass, snow or water stops the wither. */
    val gaps: List<BlockPos>

    /** Every cell that takes a block, body first. */
    val cells: List<BlockPos>

    init {
        val middle = base.relative(up)
        val top = middle.relative(up)
        body = listOf(base, middle, middle.relative(row, -1), middle.relative(row))
        heads = listOf(top, top.relative(row, -1), top.relative(row))
        gaps = listOf(base.relative(row, -1), base.relative(row))
        cells = body + heads
    }

    val upright: Boolean get() = up == Direction.UP

    fun isHead(pos: BlockPos): Boolean = pos == heads[0] || pos == heads[1] || pos == heads[2]

    /** The middle of the base cell, where the wither appears. */
    val anchor: Vec3 get() = Vec3.atCenterOf(base)

    /** The wither's box as it appears, or [drop] blocks lower once it has started to sink. */
    fun witherBox(drop: Double = 0.0): AABB = AABB(
        base.x + WITHER_INSET,
        base.y + WITHER_LIFT - drop,
        base.z + WITHER_INSET,
        base.x + 1 - WITHER_INSET,
        base.y + WITHER_LIFT + WITHER_HEIGHT - drop,
        base.z + 1 - WITHER_INSET,
    )

    /** The box a block in [pos] fills: a whole cell for soul sand, a skull's for a head. */
    fun blockBox(pos: BlockPos): AABB = if (isHead(pos)) {
        AABB(pos.x + SKULL_INSET, pos.y.toDouble(), pos.z + SKULL_INSET, pos.x + 1 - SKULL_INSET, pos.y + SKULL_HEIGHT, pos.z + 1 - SKULL_INSET)
    } else {
        AABB(pos)
    }

    override fun equals(other: Any?): Boolean = other is WitherLayout && other.base == base && other.up == up && other.row.axis == row.axis

    override fun hashCode(): Int = (base.hashCode() * 31 + up.ordinal) * 31 + row.axis.ordinal

    override fun toString(): String = "${base.x}, ${base.y}, ${base.z}"

    companion object {
        /** Standing up as built by hand, with the row along either axis. */
        val UPRIGHT = listOf(Direction.UP to Direction.EAST, Direction.UP to Direction.SOUTH)

        /** Lying on the ground, the skulls toward each side. Every cell then rests on the ground. */
        val FLAT =
            listOf(
                Direction.NORTH to Direction.EAST,
                Direction.SOUTH to Direction.EAST,
                Direction.EAST to Direction.SOUTH,
                Direction.WEST to Direction.SOUTH,
            )

        /** How far a new wither with nothing under it sinks in its first ticks: gravity on a hovering mob, damped as vanilla's. */
        private val SINKING = doubleArrayOf(0.0, 0.0, 0.05, 0.12, 0.21, 0.31, 0.42, 0.53, 0.64, 0.75, 0.87, 0.98, 1.09)

        /** Blocks a tick it keeps sinking at after that. */
        private const val SINK_SPEED = 0.114

        /** How far a wither in mid-air has sunk after [ticks], and never less than a block. */
        fun sinkAfter(ticks: Int): Double {
            val last = SINKING.size - 1
            val sunk = if (ticks <= last) SINKING[ticks.coerceAtLeast(0)] else SINKING[last] + (ticks - last) * SINK_SPEED
            return maxOf(sunk, 1.0)
        }

        /** Vanilla's wither: 0.9 wide, 3.5 tall, put 0.55 above the base cell's floor. */
        private const val WITHER_INSET = 0.05
        private const val WITHER_LIFT = 0.55
        private const val WITHER_HEIGHT = 3.5

        /** A standing skull: 8 by 8 by 8 pixels in the middle of the cell's floor. */
        private const val SKULL_INSET = 0.25
        private const val SKULL_HEIGHT = 0.5
    }
}
