package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.Timer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.ItemList
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack

/** Throws out the items you have listed as junk. */
class InventoryCleaner :
    Module(
        name = "InventoryCleaner",
        description = "Drops the items you list as junk",
        category = Category.PLAYER,
    ) {
    private val items =
        text(
            "Items",
            "Item ids to drop, separated by commas; the minecraft: prefix is optional",
            "netherrack,cobblestone,cobbled_deepslate,dirt,gravel,andesite,diorite,granite,tuff,rotten_flesh,poisonous_potato",
            512,
        )
    private val mode = enum("Mode", listOf("Drop Listed", "Keep Listed"), 0, "Drop what is listed, or drop everything that is not")
    private val hotbar = bool("Hotbar", "Also clean the hotbar", false)
    private val delay = int("Delay", "Milliseconds between throws", 150, 0, 1000)
    private val inventoryPolicy =
        enum(
            "Click Policy",
            InventoryManager.ClickPolicy.labels,
            1,
            "Grim cancels inventory clicks while you move. Wait throws once you stop; Pause lets go of movement for a tick; Off clicks anyway",
        )

    private val timer = Timer()
    private val listed = ItemList(items)

    override fun onEnable() {
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            // Another container open means the slot numbers below mean something else.
            if (player.containerMenu !== player.inventoryMenu) return@onEvent
            if (!player.inventoryMenu.carried.isEmpty) return@onEvent
            if (!timer.passed(delay.value.toLong())) return@onEvent

            val slot = findJunk(player.inventoryMenu.slots.map { it.item }) ?: return@onEvent
            if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(inventoryPolicy.current))) return@onEvent

            // Button 1 throws the whole stack.
            event.mc.gameMode?.handleContainerInput(player.inventoryMenu.containerId, slot, 1, ContainerInput.THROW, player)
            timer.reset()
        }
    }

    /** Menu slot of the first junk stack: main inventory 9..35, hotbar 36..44. */
    private fun findJunk(stacks: List<ItemStack>): Int? {
        val last = if (hotbar.value) 44 else 35
        for (slot in 9..last) {
            val stack = stacks.getOrNull(slot) ?: continue
            if (stack.isEmpty) continue
            val isListed = stack in listed
            if (if (mode.value == 0) isListed else !isListed) return slot
        }
        return null
    }
}
