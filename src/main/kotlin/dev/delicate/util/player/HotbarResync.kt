package dev.delicate.util.player

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.HashedStack
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.item.ItemStack

/**
 * Fixes the hotbar when Grim answers a refused click with the wrong item. Grim resends the main-hand slot from the
 * server's own hand, so when a lag spike delivers the click before the slot change, the old item lands in the new slot
 * on screen and is never corrected.
 *
 * Each refusable click is watched for that resend. A stack that is neither the one clicked with nor one fewer triggers
 * a full inventory resend: an empty click outside the window with an invalid state id, sent once the player stands
 * still (Grim's MultiActionsC).
 */
object HotbarResync : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    private class Watch(
        val stack: ItemStack,
        val until: Int,
    )

    /**
     * One watch per hotbar slot, as a click from another slot can follow before the first one's answer arrives and must
     * not end its watch.
     */
    private val watches = arrayOfNulls<Watch>(HOTBAR_SLOTS)

    /** The server sent a hotbar slot it can't hold, so the inventory is to be sent again. */
    private var due = false

    /** A click the server may refuse went out from hotbar [slot] holding [stack]: its answer may resend that slot. */
    fun watch(
        player: LocalPlayer,
        slot: Int,
        stack: ItemStack,
    ) {
        if (slot !in 0..8 || stack.isEmpty) return
        watches[slot] = Watch(stack.copy(), player.tickCount + WATCH_TICKS + 2 * AirTrial.pingTicks(player))
    }

    /** The server put [stack] in [slot] of window [containerId]: from the packet handler, on the client thread. */
    fun onSetSlot(
        containerId: Int,
        slot: Int,
        stack: ItemStack,
    ) {
        val player = mc.player ?: return
        if (containerId != InventoryMenu.CONTAINER_ID) return
        val index = slot - InventoryMenu.USE_ROW_SLOT_START
        if (index !in watches.indices) return
        val watched = watches[index] ?: return
        watches[index] = null
        if (player.tickCount <= watched.until && !fits(stack, watched.stack)) due = true
    }

    /** The stack clicked with, refused, or one fewer, kept. */
    private fun fits(
        stack: ItemStack,
        clicked: ItemStack,
    ): Boolean {
        if (stack.isEmpty) return clicked.count == 1
        return ItemStack.isSameItemSameComponents(stack, clicked) && stack.count in clicked.count - 1..clicked.count
    }

    /** Start of the tick: asks for the inventory again once that is owed and a click can go. */
    fun tick() {
        if (!due) return
        val player = mc.player ?: return
        val menu = player.inventoryMenu
        // With another window open the server ignores a click on this one, and an item on the cursor would be thrown out.
        if (player.containerMenu !== menu || !menu.carried.isEmpty || !player.isAlive || player.isSpectator) return
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.PAUSE)) return

        val stale = (menu.stateId - 1) and STATE_ID_MASK
        player.connection.send(
            ServerboundContainerClickPacket(menu.containerId, stale, OUTSIDE, 0, ContainerInput.PICKUP, Int2ObjectMaps.emptyMap(), HashedStack.EMPTY),
        )
        due = false
    }

    override fun onReset(reason: ResetReason) {
        watches.fill(null)
        due = false
    }

    private const val HOTBAR_SLOTS = 9

    /** Ticks, on top of the round trip, a click's answer is watched for. */
    private const val WATCH_TICKS = 20

    /** A click outside the window: with nothing on the cursor it does nothing. */
    private const val OUTSIDE: Short = -999

    /** Menu state ids wrap at 15 bits. */
    private const val STATE_ID_MASK = 0x7FFF
}
