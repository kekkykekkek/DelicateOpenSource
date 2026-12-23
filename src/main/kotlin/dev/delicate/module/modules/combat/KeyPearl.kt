package dev.delicate.module.modules.combat

import dev.delicate.command.CommandManager
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.player.InventoryManager
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Items

/** Throws an ender pearl where you are looking, from wherever it sits in the hotbar, then switches itself off. */
class KeyPearl :
    Module(
        name = "KeyPearl",
        description = "Throws an ender pearl from the hotbar, then turns itself off",
        category = Category.COMBAT,
    ) {
    private val offhand = bool("Offhand", "Use a pearl in the off hand first", true)
    private val skipCooldown = bool("Skip On Cooldown", "Do nothing while pearls are on cooldown", true)

    override fun onEnable() {
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent disable()
            val gameMode = event.mc.gameMode ?: return@onEvent disable()

            if (skipCooldown.value && player.cooldowns.isOnCooldown(Items.ENDER_PEARL.defaultInstance)) return@onEvent disable()

            if (offhand.value && player.offhandItem.`is`(Items.ENDER_PEARL)) {
                gameMode.useItem(player, InteractionHand.OFF_HAND)
                return@onEvent disable()
            }

            val slot = InventoryManager.findHotbarSlot(Items.ENDER_PEARL)
            if (slot == -1) {
                CommandManager.chat("§cNo ender pearl in your hotbar")
                return@onEvent disable()
            }
            if (InventoryManager.swap(slot) { gameMode.useItem(player, InteractionHand.MAIN_HAND) }) disable()
        }
    }
}
