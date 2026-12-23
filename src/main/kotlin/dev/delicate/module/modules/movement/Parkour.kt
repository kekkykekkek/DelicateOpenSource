package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.player.Edges

/** Jumps at the last moment before you run off a block. */
class Parkour :
    Module(
        name = "Parkour",
        description = "Jumps automatically at the very edge of a block",
        category = Category.MOVEMENT,
    ) {
    private val onlySprinting = bool("Only Sprinting", "Only jump while sprinting", true)
    private val lead = float("Lead", "Ticks of motion ahead to judge the edge by; more jumps earlier", 1f, 0.5f, 2f)
    private val minDrop = float("Min Drop", "Only jump at drops deeper than this; 0.5 also jumps off slabs and stairs", 0.6f, 0.5f, 2f)

    override fun onEnable() {
        onEvent<MovementInputEvent> { event ->
            if (!event.hasInput || event.sneak || event.jump) return@onEvent
            val player = mc.player ?: return@onEvent
            if (!player.onGround() || player.isPassenger() || player.isInWater || player.onClimbable()) return@onEvent
            if (onlySprinting.value && !player.isSprinting && !event.sprint) return@onEvent
            val (dx, dz) = Edges.nextStep(player, event.forward, event.sideways, lead.value.toDouble())
            if (Edges.wouldFall(player, dx, dz, minDrop.value.toDouble())) event.jump = true
        }
    }
}
