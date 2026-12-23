package dev.delicate.util.player

import dev.delicate.module.setting.ModColor
import dev.delicate.render.BoxStyle
import dev.delicate.render.GeometrySink
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB

/** How a dig sent by packet shows, since vanilla draws only its own: a box filling with progress, and vanilla's crack. */
object DigVisuals {
    private val mc
        get() = Minecraft.getInstance()

    /** Crack ids, at the bottom of the int range: entities count up from 0 and FakePlayer down from -1. */
    private const val CRACK_ID = Int.MIN_VALUE
    private const val CRACK_SLOTS = 2
    private const val CRACK_STAGES = 10

    /** A box on [pos] that fills from its middle and fades from [start] to [end] as [progress] goes 0..1. */
    fun box(
        scope: GeometrySink,
        pos: BlockPos,
        progress: Float,
        start: ModColor,
        end: ModColor,
    ) {
        val p = progress.coerceIn(0f, 1f)
        val rgb =
            ((start.r + (end.r - start.r) * p).toInt() shl 16) or
                ((start.g + (end.g - start.g) * p).toInt() shl 8) or
                (start.b + (end.b - start.b) * p).toInt()
        val alpha = (start.a + (end.a - start.a) * p) / 255f
        val box = AABB(pos)
        BoxStyle.draw(scope, box, rgb, alpha * 0.4f)
        BoxStyle.draw(scope, box.deflate(0.5 * (1.0 - p)), rgb, alpha, BoxStyle.Shape.FILL)
    }

    /** Vanilla's crack on [pos] for [progress] 0..1, in [slot] (0 or 1) so two can show at once; null or 0 clears it. */
    fun crack(
        slot: Int,
        pos: BlockPos?,
        progress: Float,
    ) {
        val level = mc.level ?: return
        if (pos == null || progress <= 0f) return level.destroyBlockProgress(CRACK_ID + slot, BlockPos.ZERO, -1)
        level.destroyBlockProgress(CRACK_ID + slot, pos, (progress * CRACK_STAGES).toInt().coerceAtMost(CRACK_STAGES - 1))
    }

    fun clearCracks() {
        for (slot in 0 until CRACK_SLOTS) crack(slot, null, 0f)
    }

    /** Whether [id] is one of [crack]'s: our own dig, not another player's. */
    fun isOwnCrack(id: Int): Boolean = id in CRACK_ID until CRACK_ID + CRACK_SLOTS
}
