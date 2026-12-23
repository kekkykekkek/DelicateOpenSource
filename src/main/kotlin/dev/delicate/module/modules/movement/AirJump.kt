package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module

/** Jumps again while airborne. */
class AirJump :
    Module(
        name = "AirJump",
        description = "Jump again in mid-air (not Grim)",
        category = Category.MOVEMENT,
    ) {
    private val maintain = bool("Maintain Level", "Holding jump keeps you at the height you last jumped from", false)

    private var level = 0

    override fun onEnable() {
        level = mc.player?.blockPosition()?.y ?: 0

        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            if (player.onGround() || player.isPassenger() || player.isFallFlying || player.isInWater || player.abilities.flying) {
                level = player.blockPosition().y
                return@onEvent
            }
            if (event.jump && !event.wasJumping) {
                level = player.blockPosition().y
                player.jumpFromGround()
            } else if (maintain.value && event.jump && player.deltaMovement.y < 0 && player.blockPosition().y <= level) {
                player.jumpFromGround()
            }
        }
    }
}
