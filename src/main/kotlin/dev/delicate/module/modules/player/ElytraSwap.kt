package dev.delicate.module.modules.player

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** Swaps the chestplate for an elytra and back on a keypress. */
class ElytraSwap :
    Module(
        name = "ElytraSwap",
        description = "Swaps between chestplate and elytra on a keypress",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    val delay = int("Delay", "Milliseconds before another swap is allowed", 200, 0, 2000)
    val announce = bool("Announce", "Say what was equipped", false)

    val inventoryPolicy =
        enum(
            "Moving",
            InventoryManager.ClickPolicy.labels,
            0,
            "Only for a replacement that is not on the hotbar: Pause lets go of movement for a tick, " +
                "Wait swaps once you stop, Off clicks anyway (Grim cancels it)",
        )

    private val timer = Timer()

    /** Queue owner, separate from the module because disabling cancels module-owned work. */
    private val task = Any()

    override fun onEnable() {
        // One-shot action: queue it and switch off.
        if (timer.passed(delay.value.toLong())) {
            ActionScheduler.submitRetained(task) { runCatching { swap() }.getOrDefault(true) }
        }
        disable()
    }

    /** False only while waiting for the player to stand still. */
    private fun swap(): Boolean {
        val player = mc.player ?: return true

        if (player.containerMenu !== player.inventoryMenu) return true

        val worn = player.inventoryMenu.getSlot(CHEST_SLOT).item
        val wearingElytra = worn.item == Items.ELYTRA

        val wanted: (ItemStack) -> Boolean =
            if (wearingElytra) {
                { isChestplate(it) }
            } else {
                { it.item == Items.ELYTRA }
            }

        val hotbar = InventoryManager.findHotbarSlot(wanted)
        if (hotbar != -1) {
            equipFromHotbar(player, hotbar)
            finish(player, wearingElytra)
            return true
        }

        val source = findInventorySlot(player, wanted)
        if (source == -1) {
            if (announce.value) {
                val missing = if (wearingElytra) "chestplate" else "elytra"
                player.displayClientMessage(Component.literal("[ElytraSwap] no $missing in your inventory"), true)
            }
            return true
        }

        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(inventoryPolicy.current))) {
            return false
        }

        val interaction = mc.gameMode ?: return true
        val syncId = player.inventoryMenu.containerId

        interaction.handleInventoryMouseClick(syncId, source, 0, ClickType.PICKUP, player)
        interaction.handleInventoryMouseClick(syncId, CHEST_SLOT, 0, ClickType.PICKUP, player)

        if (!player.inventoryMenu.carried.isEmpty) {
            interaction.handleInventoryMouseClick(syncId, source, 0, ClickType.PICKUP, player)
        }

        finish(player, wearingElytra)
        return true
    }

    /** Equips by using the hotbar piece (vanilla `Equippable` swap). */
    private fun equipFromHotbar(
        player: LocalPlayer,
        slot: Int,
    ) {
        val interaction = mc.gameMode ?: return
        InventoryManager.swapUnlessHeld(slot) { interaction.useItem(player, InteractionHand.MAIN_HAND) }
    }

    private fun finish(
        player: LocalPlayer,
        wasWearingElytra: Boolean,
    ) {
        timer.reset()

        if (announce.value) {
            val now = if (wasWearingElytra) "chestplate" else "elytra"
            player.displayClientMessage(Component.literal("[ElytraSwap] equipped $now"), true)
        }
    }

    private fun findInventorySlot(
        player: LocalPlayer,
        predicate: (ItemStack) -> Boolean,
    ): Int {
        val handler = player.inventoryMenu

        for (slot in MAIN_SLOT_START..HOTBAR_SLOT_END) {
            if (predicate(handler.getSlot(slot).item)) return slot
        }

        return -1
    }

    private fun isChestplate(stack: ItemStack): Boolean = stack.item == Items.NETHERITE_CHESTPLATE ||
        stack.item == Items.DIAMOND_CHESTPLATE ||
        stack.item == Items.IRON_CHESTPLATE ||
        stack.item == Items.GOLDEN_CHESTPLATE ||
        stack.item == Items.CHAINMAIL_CHESTPLATE ||
        stack.item == Items.COPPER_CHESTPLATE ||
        stack.item == Items.LEATHER_CHESTPLATE

    private companion object {
        /** Armour slots run 5..8 head to feet, so the chestplate is 6. */
        const val CHEST_SLOT = 6

        const val MAIN_SLOT_START = 9
        const val HOTBAR_SLOT_END = 44
    }
}
