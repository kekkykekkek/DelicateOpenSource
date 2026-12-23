package dev.delicate.util.player

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.ClientTickEvent
import net.minecraft.client.Minecraft

/**
 * Ticks your player has been on the server since joining or last respawning, as ServerPlayerGameMode.gameTicks counts
 * them; 26.3 times a parked dig by it. Kept across dimension changes, unlike the client's tickCount. Can only read
 * high, never low.
 */
object SessionTicks : Resettable {
    var ticks = 0
        private set

    fun init() {
        EventBus.on<ClientTickEvent> { if (Minecraft.getInstance().player != null) ticks++ }
    }

    override fun onReset(reason: ResetReason) {
        if (reason != ResetReason.WORLD_CHANGE) ticks = 0
    }
}
