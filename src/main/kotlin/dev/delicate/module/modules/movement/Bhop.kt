package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys

class Bhop :
    Module(
        name = "Bhop",
        description = "Holds jump while sprinting to keep the vanilla sprint-jump boost",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val requireSprint = bool("Require Sprint", "Only jump while sprinting", true)
    val pauseOnSneak = bool("Pause On Sneak", "Stop while sneaking", true)
    val pauseOnUse = bool("Pause Use", "Stop while using an item", true)

    override fun onEnable() {
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent

            if (!event.hasInput) return@onEvent
            if (pauseOnSneak.value && event.sneak) return@onEvent
            if (pauseOnUse.value && player.isUsingItem) return@onEvent
            if (requireSprint.value && !player.isSprinting && !event.sprint) return@onEvent

            if (player.isPassenger() || player.isFallFlying) return@onEvent
            if (player.isInWater || player.isInLava || player.onClimbable()) return@onEvent

            event.jump = true
        }
    }
}
