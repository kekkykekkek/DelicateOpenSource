package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.mixin.accessor.LivingEntityAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys

/** Clears the ten-tick pause vanilla inserts between jumps. */
class NoJumpDelay :
    Module(
        name = "NoJumpDelay",
        description = "Shortens the cooldown between consecutive jumps",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    private val delay = int("Delay", "Ticks between jumps while you hold jump. Vanilla is 10", 0, 0, 9)

    override fun onEnable() {
        onEvent<MovementInputEvent> {
            val player = mc.player ?: return@onEvent

            @Suppress("CAST_NEVER_SUCCEEDS")
            val accessor = player as LivingEntityAccessor

            if (accessor.getJumpingCooldown() > delay.value) accessor.setJumpingCooldown(delay.value)
        }
    }
}
