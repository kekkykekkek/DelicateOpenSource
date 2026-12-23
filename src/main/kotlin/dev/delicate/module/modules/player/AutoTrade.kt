package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.player.InventoryManager
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MerchantMenu
import net.minecraft.world.item.Items
import net.minecraft.world.item.trading.ItemCost
import net.minecraft.world.item.trading.MerchantOffer

/** Makes the trades you want while a villager's trading screen is open. */
class AutoTrade :
    Module(
        name = "AutoTrade",
        description = "Makes the listed trades whenever a villager's trading screen is open",
        category = Category.PLAYER,
    ) {
    private val items =
        text("Items", "Result item ids to trade for, separated by commas; the minecraft: prefix is optional", "emerald", 512)
    private val maxPrice = int("Max Price", "Skip offers costing more emeralds than this. 64 means any price", 64, 1, 64)
    private val delay = int("Delay", "Ticks between trades", 2, 0, 20)
    private val closeWhenDone = bool("Close When Done", "Close the screen once there is nothing left to trade", false)
    private val inventoryPolicy =
        enum(
            "Click Policy",
            InventoryManager.ClickPolicy.labels,
            1,
            "Grim cancels inventory clicks while you move. Wait trades once you stop; Pause lets go of movement for a tick; Off clicks anyway",
        )

    private var parsedFrom = ""
    private var listed: Set<String> = emptySet()

    private var containerId = -1

    /** Offers done or given up on in this screen. */
    private val finished = IntOpenHashSet()

    /** The offer selected and waiting for its result to be taken, or -1. */
    private var pending = -1
    private var waited = 0
    private var cooldown = 0

    override fun onEnable() {
        reset(-1)
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val menu = player.containerMenu as? MerchantMenu
            if (menu == null) {
                if (containerId != -1) reset(-1)
                return@onEvent
            }
            if (menu.containerId != containerId) reset(menu.containerId)
            if (cooldown > 0) {
                cooldown--
                return@onEvent
            }
            if (!menu.carried.isEmpty) return@onEvent
            tick(player, menu)
        }
    }

    private fun reset(id: Int) {
        containerId = id
        finished.clear()
        pending = -1
        waited = 0
        cooldown = 0
    }

    private fun tick(
        player: LocalPlayer,
        menu: MerchantMenu,
    ) {
        if (pending >= 0) {
            if (menu.getSlot(RESULT_SLOT).hasItem()) {
                if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(inventoryPolicy.current))) return
                // Shift-clicking the result repeats the trade until the payment runs out.
                mc.gameMode?.handleContainerInput(menu.containerId, RESULT_SLOT, 0, ContainerInput.QUICK_MOVE, player)
                pending = -1
                cooldown = delay.value
            } else if (++waited > RESULT_TIMEOUT_TICKS) {
                finished.add(pending)
                pending = -1
            }
            return
        }

        refreshList()
        val offers = menu.offers
        for (index in offers.indices) {
            if (index in finished) continue
            val offer = offers[index]
            if (!wanted(player, offer)) {
                finished.add(index)
                continue
            }
            menu.setSelectionHint(index)
            menu.tryMoveItems(index)
            player.connection.send(ServerboundSelectTradePacket(index))
            pending = index
            waited = 0
            // Taken again after this round, since stock may remain; unaffordable stops it then.
            return
        }

        if (closeWhenDone.value) player.closeContainer()
    }

    private fun wanted(
        player: LocalPlayer,
        offer: MerchantOffer,
    ): Boolean {
        if (offer.isOutOfStock) return false
        val id = BuiltInRegistries.ITEM.getKey(offer.result.item).toString()
        if (id !in listed) return false

        val costA = offer.costA
        val costB = offer.costB
        val emeralds = (if (costA.`is`(Items.EMERALD)) costA.count else 0) + (if (costB.`is`(Items.EMERALD)) costB.count else 0)
        if (maxPrice.value < MAX_PRICE_ANY && emeralds > maxPrice.value) return false

        if (carried(player, offer.itemCostA) < costA.count) return false
        val secondCost = offer.itemCostB.orElse(null) ?: return true
        return carried(player, secondCost) >= costB.count
    }

    /** How much of [cost] the player has, counting what already sits in the payment slots. */
    private fun carried(
        player: LocalPlayer,
        cost: ItemCost,
    ): Int {
        var total = 0
        val slots = player.containerMenu.slots
        // Menu positions, not Slot.index: that is the slot's place in its own container.
        for (menuSlot in slots.indices) {
            if (menuSlot == RESULT_SLOT) continue
            val stack = slots[menuSlot].item
            if (!stack.isEmpty && cost.test(stack)) total += stack.count
        }
        return total
    }

    private fun refreshList() {
        val raw = items.value
        if (raw == parsedFrom) return
        parsedFrom = raw
        listed =
            raw
                .split(',', ' ', ';')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .map { if (':' in it) it else "minecraft:$it" }
                .toSet()
    }

    private companion object {
        const val RESULT_SLOT = 2
        const val RESULT_TIMEOUT_TICKS = 10
        const val MAX_PRICE_ANY = 64
    }
}
