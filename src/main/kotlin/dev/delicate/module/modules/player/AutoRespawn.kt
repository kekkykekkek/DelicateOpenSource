package dev.delicate.module.modules.player

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys
import net.minecraft.client.gui.screens.DeathScreen

/** Clicks respawn for you. */
class AutoRespawn :
    Module(
        name = "AutoRespawn",
        description = "Respawns automatically after death",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    val delay = int("Delay", "Ticks to wait on the death screen first", 5, 0, 100)

    private var waited = 0

    override fun onEnable() {
        waited = 0

        onEvent<ClientTickEvent> { event ->
            val client = event.mc

            if (client.gui.screen() !is DeathScreen) {
                waited = 0
                return@onEvent
            }

            if (waited < delay.value) {
                waited++
                return@onEvent
            }

            waited = 0

            val player = client.player ?: return@onEvent
            player.respawn()
            client.gui.setScreen(null)
        }
    }

    override fun onDisable() {
        waited = 0
    }
}
