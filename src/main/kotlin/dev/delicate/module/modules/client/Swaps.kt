package dev.delicate.module.modules.client

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.player.InventoryManager

/** Shared hotbar-swap settings. Applied while enabled; disabling restores the default, silent swaps. */
class Swaps :
    Module(
        name = "Swaps",
        description = "How modules without their own Silent switch swap to the item they use: silently by default",
        category = Category.CLIENT,
        bindable = false,
    ) {
    private val silent =
        bool(
            "Silent",
            "Swap on the server only, so your hotbar never flicks to the block or item a module uses. Covers every module " +
                "without a Silent switch of its own (AutoTrap, HoleFill, BedAura, AutoPot and the like); those with one keep theirs",
            true,
        )

    override fun onEnable() {
        apply()
        onEvent<PreTickEvent> { apply() }
    }

    override fun onDisable() {
        InventoryManager.silentSwaps = true
    }

    private fun apply() {
        InventoryManager.silentSwaps = silent.value
    }
}
