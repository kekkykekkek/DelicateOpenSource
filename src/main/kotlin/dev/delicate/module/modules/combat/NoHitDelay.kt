package dev.delicate.module.modules.combat

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.mixin.accessor.MinecraftClientAccessor
import dev.delicate.mixin.accessor.MultiPlayerGameModeAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys

/** Removes the lockouts vanilla puts between one click and the next. */
class NoHitDelay :
    Module(
        name = "NoHitDelay",
        description = "Removes the client cooldowns after a missed swing and between block breaks",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    private val missDelay =
        bool("Miss Delay", "Clear the ten tick lockout vanilla applies after a swing that hits nothing", true)

    private val breakDelay =
        bool("Break Delay", "Clear the pause between finishing one block break and starting the next", true)

    override fun onEnable() {
        onEvent<ClientTickEvent> { event ->
            val mc = event.mc
            if (mc.player == null) return@onEvent

            if (missDelay.value) {
                @Suppress("CAST_NEVER_SUCCEEDS")
                val accessor = mc as MinecraftClientAccessor
                if (accessor.delicateMissTime() > 0) accessor.delicateSetMissTime(0)
            }

            if (breakDelay.value) {
                @Suppress("CAST_NEVER_SUCCEEDS")
                val gameMode = mc.gameMode as? MultiPlayerGameModeAccessor ?: return@onEvent
                if (gameMode.delicateDestroyDelay() > 0) gameMode.delicateSetDestroyDelay(0)
            }
        }
    }
}
