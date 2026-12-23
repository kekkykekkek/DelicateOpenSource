package dev.delicate.module.modules.player

import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.Timer
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack

/** Tops a hotbar stack back up from the rest of the inventory before it runs out. */
class Replenish :
    Module(
        name = "Replenish",
        description = "Refills hotbar stacks from your inventory before they run out",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    val threshold = int("Threshold", "Refill once a stack drops to this count", 8, 1, 63)
    val delay = int("Delay", "Milliseconds between refills", 250, 0, 2000)
    val offhand = bool("Offhand", "Also refill the offhand", true)
    val heldOnly = bool("Held Only", "Only refill the slot you are holding", false)

    val inventoryPolicy =
        enum(
            "Moving",
            InventoryManager.ClickPolicy.labels,
            1,
            "Grim cancels inventory clicks while you sprint or hold a movement key, which silently " +
                "desyncs the stack. Wait refills once you stop; Pause lets go of movement for a tick; Off clicks anyway",
        )

    private val timer = Timer()

    override fun onEnable() {
        timer.reset()

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent

            if (player.containerMenu !== player.inventoryMenu) return@onEvent
            if (!timer.passed(delay.value.toLong())) return@onEvent

            if (refillOnce(player)) timer.reset()
        }
    }

    private fun refillOnce(player: LocalPlayer): Boolean {
        val inventory = player.inventory

        if (offhand.value && tryRefill(player, OFFHAND_SLOT, player.offhandItem)) return true

        val selected = inventory.selectedSlot

        for (i in 0..8) {
            if (heldOnly.value && i != selected) continue

            val stack = inventory.getItem(i)
            if (tryRefill(player, HOTBAR_SLOT_START + i, stack)) return true
        }

        return false
    }

    private fun tryRefill(
        player: LocalPlayer,
        destSlot: Int,
        stack: ItemStack,
    ): Boolean {
        if (stack.isEmpty) return false
        if (!stack.isStackable) return false
        if (stack.count > threshold.value) return false

        val donor = findDonor(player, stack) ?: return false

        // Deferred: report nothing done so the delay timer doesn't start.
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(inventoryPolicy.current))) return false

        val interaction = mc.gameMode ?: return false
        val syncId = player.inventoryMenu.containerId

        interaction.handleContainerInput(syncId, donor, 0, ContainerInput.PICKUP, player)
        interaction.handleContainerInput(syncId, destSlot, 0, ContainerInput.PICKUP, player)

        // Whatever would not fit is still on the cursor; hand it back.
        if (!player.inventoryMenu.carried.isEmpty) {
            interaction.handleContainerInput(syncId, donor, 0, ContainerInput.PICKUP, player)
        }

        return true
    }

    /** Donors are searched in the main inventory only. */
    private fun findDonor(
        player: LocalPlayer,
        stack: ItemStack,
    ): Int? {
        val handler = player.inventoryMenu

        var best: Int? = null
        var bestCount = 0

        for (slot in MAIN_SLOT_START..MAIN_SLOT_END) {
            val candidate = handler.getSlot(slot).item
            if (candidate.isEmpty) continue
            if (!ItemStack.isSameItemSameComponents(candidate, stack)) continue

            if (candidate.count > bestCount) {
                bestCount = candidate.count
                best = slot
            }
        }

        return best
    }

    private companion object {
        /** Main inventory, i.e. the three rows above the hotbar. */
        const val MAIN_SLOT_START = 9
        const val MAIN_SLOT_END = 35

        const val HOTBAR_SLOT_START = 36
        const val OFFHAND_SLOT = 45
    }
}
