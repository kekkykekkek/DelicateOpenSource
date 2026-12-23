package dev.delicate.util.combat

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import kotlin.math.roundToInt

/** Pause On Kill: which deaths count as a kill of yours, and how long the pause after one lasts. */
object KillWatch {
    /** Blocks within which another player's death counts: as far as a crystal or anchor fight reaches. */
    const val RANGE = 10.0

    private const val TICKS_PER_SECOND = 20

    fun isNearbyKill(
        mc: Minecraft,
        entity: LivingEntity,
    ): Boolean {
        val player = mc.player ?: return false
        return entity is Player && entity !== player && entity.distanceToSqr(player) <= RANGE * RANGE
    }

    /** Pause Seconds in client ticks, at least one. */
    fun pauseTicks(seconds: Float): Int = (seconds * TICKS_PER_SECOND).roundToInt().coerceAtLeast(1)
}
