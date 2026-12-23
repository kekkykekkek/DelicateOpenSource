package dev.delicate.module.modules.misc

import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.network.chat.Component

/** Asks before the pause menu's Disconnect button takes you off the server. */
class AntiQuit :
    Module(
        name = "AntiQuit",
        description = "Asks before the Disconnect button leaves the server",
        category = Category.MISC,
    ) {
    private val singleplayer = bool("Singleplayer", "Also ask when leaving a singleplayer world", false)

    /** Set while the confirmed disconnect is going through, so it is not asked about again. */
    private var confirmed = false

    /** True when the disconnect was held for a confirmation instead. */
    fun intercept(message: Component): Boolean {
        if (!enabled || confirmed) return false
        if (mc.hasSingleplayerServer() && !singleplayer.value) return false

        mc.gui.setScreen(
            ConfirmScreen(
                { yes ->
                    if (yes) {
                        confirmed = true
                        try {
                            mc.disconnectFromWorld(message)
                        } finally {
                            confirmed = false
                        }
                    } else {
                        mc.gui.setScreen(PauseScreen(true))
                    }
                },
                Component.literal("Leave the server?"),
                Component.literal("AntiQuit is on. Choose Yes to disconnect."),
            ),
        )
        return true
    }
}
