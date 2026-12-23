package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen

/** Turns for you while gliding on an elytra, so it circles hands-free for AFK or holding a spot. */
class Spiral :
    Module(
        name = "Spiral",
        description = "Circles automatically while gliding on an elytra",
        category = Category.MOVEMENT,
    ) {
    private val speed = float("Turn Speed", "Degrees of yaw turned each tick; higher is a tighter circle", 4f, 0.5f, 20f)
    private val clockwise = bool("Clockwise", "Circle to the right instead of the left", true)
    private val forward = bool("Hold Forward", "Press forward while circling, so you keep gliding", true)
    private val holdPitch = bool("Hold Pitch", "Keep a steady pitch for a smooth circle instead of whatever you were looking at", true)
    private val pitch = float("Pitch", "Pitch to hold while circling; positive looks down for a gentle descent", 8f, -30f, 40f).visibleWhen { holdPitch.value }

    override fun onEnable() {
        onEvent<TickEvent> {
            val player = mc.player ?: return@onEvent
            if (!player.isFallFlying) return@onEvent
            player.yRot += if (clockwise.value) speed.value else -speed.value
            if (holdPitch.value) player.xRot = pitch.value
        }

        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            if (forward.value && player.isFallFlying) event.forward = 1f
        }
    }
}
