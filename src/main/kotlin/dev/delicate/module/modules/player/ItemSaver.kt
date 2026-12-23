package dev.delicate.module.modules.player

import dev.delicate.command.CommandManager
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.player.InventoryManager
import net.minecraft.world.item.ItemStack

/** Takes a tool out of your hand before its last use breaks it. */
class ItemSaver :
    Module(
        name = "ItemSaver",
        description = "Switches off a tool before its last use breaks it",
        category = Category.PLAYER,
    ) {
    private val threshold = int("Uses Left", "Switch away at this many uses left", 5, 1, 64)
    private val onlyEnchanted = bool("Only Enchanted", "Only protect tools with enchantments", false)
    private val notify = bool("Notify", "Say in chat when a tool was saved", true)

    override fun onEnable() {
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val held = player.mainHandItem
            if (!atRisk(held)) return@onEvent

            event.mc.gameMode?.stopDestroyBlock()
            val safe = InventoryManager.findHotbarSlot { !atRisk(it) && (it.isEmpty || !it.isDamageableItem) }
            if (safe == -1 || !InventoryManager.select(safe)) return@onEvent

            if (notify.value) {
                CommandManager.chat("§eSaved §f${held.hoverName.string} §ewith §f${held.maxDamage - held.damageValue} §euses left")
            }
        }
    }

    private fun atRisk(stack: ItemStack): Boolean {
        if (stack.isEmpty || !stack.isDamageableItem || stack.maxDamage <= 0) return false
        if (onlyEnchanted.value && !stack.isEnchanted) return false
        return stack.maxDamage - stack.damageValue <= threshold.value
    }
}
