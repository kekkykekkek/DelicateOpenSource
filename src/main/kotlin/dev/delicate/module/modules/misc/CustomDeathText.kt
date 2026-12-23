package dev.delicate.module.modules.misc

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.mixin.accessor.ScreenAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.client.gui.screens.DeathScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/** Puts your own words on the death screen in place of "You Died!". */
class CustomDeathText :
    Module(
        name = "CustomDeathText",
        description = "Shows your own text on the death screen in place of You Died!",
        category = Category.MISC,
    ) {
    private val messages =
        text(
            "Messages",
            "Shown in place of You Died!; separate several with | to pick one at random each death. & starts a colour code",
            "&cUnlucky | &cNot this time | &cRespawn and get them back",
            MAX_TEXT,
        )

    /** The death screen already given its text, so it is picked once per death. */
    private var done: Screen? = null

    override fun onEnable() {
        done = null

        onEvent<ClientTickEvent> { event ->
            val screen = event.mc.gui.screen() as? DeathScreen
            if (screen == null) {
                done = null
                return@onEvent
            }
            if (screen === done) return@onEvent
            done = screen

            val options = messages.value.split('|').map { it.trim() }.filter { it.isNotEmpty() }
            if (options.isEmpty()) return@onEvent
            val line = options.random().replace('&', '§')

            @Suppress("CAST_NEVER_SUCCEEDS")
            (screen as ScreenAccessor).delicateSetTitle(Component.literal(line))
        }
    }

    private companion object {
        const val MAX_TEXT = 256
    }
}
