package dev.delicate.util.player

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.Direction
import net.minecraft.world.level.Level

/** Putting your box a hair into the wall beside you, and what the vanilla server makes of that. */
object WallEdge {
    /** How far into the wall the box reaches: under the server's 1e-5 allowance, well over the 1e-7 its shape maths rounds away. */
    const val OVERLAP = 9.0E-6

    /** The coordinate on [facing]'s axis that puts [player]'s box [OVERLAP] into the block on that side of its own. */
    fun edgeCoordinate(
        player: LocalPlayer,
        facing: Direction,
    ): Double {
        val cell = player.blockPosition()
        val half = player.bbWidth / 2.0
        val base = if (facing.axis == Direction.Axis.X) cell.x.toDouble() else cell.z.toDouble()
        return if (facing.stepX + facing.stepZ > 0) base + 1.0 - half + OVERLAP else base + half - OVERLAP
    }

    /** Moves [player] on [facing]'s axis only, so its box reaches [OVERLAP] into the block on that side. */
    fun nudge(
        player: LocalPlayer,
        facing: Direction,
    ) {
        val edge = edgeCoordinate(player, facing)
        if (facing.axis == Direction.Axis.X) player.setPos(edge, player.y, player.z) else player.setPos(player.x, player.y, edge)
    }

    /** Whether the block beside [player]'s own on [facing]'s side, at the feet or the head, is something to push into. */
    fun wallAhead(
        level: Level,
        player: LocalPlayer,
        facing: Direction,
    ): Boolean {
        val feet = player.blockPosition().relative(facing)
        val head = feet.above()
        return !level.getBlockState(feet).getCollisionShape(level, feet).isEmpty ||
            !level.getBlockState(head).getCollisionShape(level, head).isEmpty
    }

    /** Whether [player]'s box, as it is, already reaches into a block: what the server needs before it lets you through. */
    fun inside(
        level: Level,
        player: LocalPlayer,
    ): Boolean = !level.noCollision(player, player.boundingBox)
}
