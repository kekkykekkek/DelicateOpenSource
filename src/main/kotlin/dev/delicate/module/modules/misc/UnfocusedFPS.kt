package dev.delicate.module.modules.misc

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module

/** Caps the frame rate while Minecraft is in the background. */
class UnfocusedFPS :
    Module(
        name = "UnfocusedFPS",
        description = "Lowers the frame rate while Minecraft is in the background, to save power and heat",
        category = Category.MISC,
    ) {
    private val fps = int("FPS", "Frame rate cap while the window does not have focus", 15, 1, 60)

    /** Your own setting, held while the cap is in place. */
    private var saved: Int? = null

    override fun onEnable() {
        onEvent<ClientTickEvent> { event ->
            if (event.mc.isWindowActive) restore() else cap()
        }
    }

    override fun onDisable() = restore()

    private fun cap() {
        if (saved != null) return
        val option = mc.options.framerateLimit()
        // Never raise it: a cap already below this one stays.
        if (option.get() <= fps.value) return
        saved = option.get()
        option.set(fps.value)
    }

    private fun restore() {
        val own = saved ?: return
        saved = null
        mc.options.framerateLimit().set(own)
    }
}
