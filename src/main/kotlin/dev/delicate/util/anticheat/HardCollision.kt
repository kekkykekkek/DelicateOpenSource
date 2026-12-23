package dev.delicate.util.anticheat

import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.animal.happyghast.HappyGhast
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.entity.vehicle.boat.AbstractBoat

/**
 * Grim's hard-collision leniency (`UncertaintyHandler.reduceOffset`): near a boat, shulker or happy ghast it forgives
 * 1.2 blocks of movement.
 */
object HardCollision {
    /** A boat, shulker or happy ghast you are not riding whose box is within [reach] of yours. */
    fun near(
        player: LocalPlayer,
        reach: Double = REACH,
    ): Boolean {
        val area = player.boundingBox.inflate(reach)
        return player.level().getEntities(player, area) { isHard(it) && it !== player.vehicle && it.boundingBox.intersects(area) }.isNotEmpty()
    }

    private fun isHard(entity: Entity): Boolean = entity.isAlive && (entity is AbstractBoat || entity is Shulker || entity is HappyGhast)

    /** Grim's own reach is 1; a margin covers its interpolated boxes being a tick behind ours. */
    private const val REACH = 0.9
}
