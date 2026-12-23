package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.world.phys.Vec3

/** Climbs any wall you walk into. */
class Spider :
    Module(
        name = "Spider",
        description = "Climb walls like a ladder (not Grim)",
        category = Category.MOVEMENT,
    ) {
    private val speed = float("Speed", "Climbing speed in blocks per tick. A ladder is 0.2", 0.2f, 0.05f, 1f)
    private val cling = bool("Cling", "Hang on the wall while sneaking", true)

    override fun onEnable() {
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            if (!player.horizontalCollision || player.onClimbable()) return@onEvent
            if (player.isPassenger() || player.isFallFlying || player.isInWater || player.abilities.flying) return@onEvent
            val velocity = player.deltaMovement
            if (cling.value && event.sneak) {
                player.deltaMovement = Vec3(velocity.x, 0.0, velocity.z)
                return@onEvent
            }
            if (!event.hasInput || velocity.y >= speed.value) return@onEvent
            player.deltaMovement = Vec3(velocity.x, speed.value.toDouble(), velocity.z)
        }
    }
}
