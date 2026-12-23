package dev.delicate.util.world.portal

import dev.delicate.util.player.InventoryManager
import dev.delicate.util.world.portal.PortalSettings.Companion.IGNITE_CHARGE
import dev.delicate.util.world.portal.PortalSettings.Companion.IGNITE_FLINT
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks

/** Which slot AutoPortal takes obsidian, throwaway blocks and the igniter from, and bringing a stack down from the inventory. */
class PortalHotbar(
    private val cfg: PortalSettings,
    private val host: PortalHost,
) {
    private val mc: Minecraft get() = Minecraft.getInstance()
    private val job: PortalJob get() = host.job

    /**
     * Swap mode hands the stack to the offhand and back, and a server tick in between can briefly show the swapped
     * hands.
     */
    fun handsUnsettled(player: LocalPlayer): Boolean = player.tickCount <= job.swapSettlesAt

    /** A hotbar slot holding what [wanted] takes, else [OFFHAND] when your offhand does. */
    private fun heldSlot(
        player: LocalPlayer,
        wanted: (ItemStack) -> Boolean,
    ): Int? {
        PortalSupplies.hotbarSlot(player, wanted)?.let { return it }
        if (handsUnsettled(player)) return null
        return OFFHAND.takeIf { wanted(player.offhandItem) }
    }

    fun obsidianSlot(player: LocalPlayer): Int? {
        heldSlot(player, PortalSupplies::isObsidian)?.let { return it }

        // Wait out a Swap click rather than call you out of obsidian.
        if (handsUnsettled(player)) return null

        if (PortalSupplies.count(player, PortalSupplies::isObsidian) == 0) {
            host.windDown("Out of obsidian with ${job.missing.size} ${if (job.missing.size == 1) "block" else "blocks"} to go.")
            return null
        }

        fetch(player, PortalSupplies::isObsidian, "obsidian")
        return null
    }

    /** A hotbar slot of throwaway blocks, junk first, falling back to obsidian the frame doesn't need. */
    fun throwawaySlot(
        level: Level,
        player: LocalPlayer,
    ): Int? {
        // The held slot may show your offhand's item for a moment after a Swap click.
        if (handsUnsettled(player)) return null

        val inventory = player.inventory
        var best = -1
        var bestScore = Int.MIN_VALUE

        for (i in 0..8) {
            val stack = inventory.getItem(i)
            if (!PortalSupplies.isThrowaway(stack)) continue

            val score = stack.count + if (PortalSupplies.isJunk(stack)) JUNK_BONUS else 0
            if (score > bestScore) {
                best = i
                bestScore = score
            }
        }
        if (best >= 0) return best
        if (PortalSupplies.isThrowaway(player.offhandItem)) return OFFHAND

        if (PortalSupplies.count(player, PortalSupplies::isThrowaway) > 0) {
            fetch(player, PortalSupplies::isThrowaway, "throwaway blocks")
            return null
        }

        val needed = job.plan?.frame?.count { !level.getBlockState(it).`is`(Blocks.OBSIDIAN) } ?: 0
        if (player.hasInfiniteMaterials() || PortalSupplies.count(player, PortalSupplies::isObsidian) > needed) {
            heldSlot(player, PortalSupplies::isObsidian)?.let { return it }
        }

        host.waitFor("It needs a few throwaway blocks, like netherrack or cobblestone.")
        return null
    }

    fun igniterSlot(player: LocalPlayer): Int? {
        if (cfg.igniter.current != IGNITE_CHARGE) PortalSupplies.hotbarSlot(player) { it.`is`(Items.FLINT_AND_STEEL) }?.let { return it }
        if (cfg.igniter.current != IGNITE_FLINT) PortalSupplies.hotbarSlot(player) { it.`is`(Items.FIRE_CHARGE) }?.let { return it }
        return OFFHAND.takeIf { isIgniter(player.offhandItem) }
    }

    /** Swaps a stack of [what] down from the inventory into the hotbar, or says why it can't. */
    fun fetch(
        player: LocalPlayer,
        wanted: (ItemStack) -> Boolean,
        what: String,
    ) {
        if (!cfg.refill.value) {
            host.waitFor("Put $what in your hotbar, or turn on Refill Hotbar.")
            return
        }

        val gameMode = mc.gameMode ?: return
        val menu = player.inventoryMenu

        var source = -1
        for (slot in MAIN_START..MAIN_END) {
            if (wanted(menu.getSlot(slot).item)) {
                source = slot
                break
            }
        }
        if (source == -1) {
            host.waitFor("Put $what in your hotbar.")
            return
        }

        val destination = spareHotbarSlot(player)
        if (destination == -1) {
            host.waitFor("Free a hotbar slot for $what.")
            return
        }

        host.waitFor("Moving $what to your hotbar.")

        // Pause movement a tick before clicking (Grim `MultiActionsC`), as the policy says.
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(cfg.moving.current))) return

        // A swap sends one click, and whatever was in the hotbar slot goes where the stack came from.
        gameMode.handleContainerInput(menu.containerId, source, destination, ContainerInput.SWAP, player)
    }

    /** An empty hotbar slot, else one holding nothing this module or your digging needs. -1 for none. */
    private fun spareHotbarSlot(player: LocalPlayer): Int {
        val inventory = player.inventory
        for (i in 0..8) {
            if (inventory.getItem(i).isEmpty) return i
        }

        for (i in 8 downTo 0) {
            if (i == inventory.selectedSlot) continue

            val stack = inventory.getItem(i)
            if (PortalSupplies.isObsidian(stack) || isIgniter(stack) || PortalSupplies.isThrowaway(stack) || stack.has(DataComponents.TOOL)) continue
            return i
        }
        return -1
    }

    fun isIgniter(stack: ItemStack): Boolean = when (cfg.igniter.current) {
        IGNITE_FLINT -> stack.`is`(Items.FLINT_AND_STEEL)
        IGNITE_CHARGE -> stack.`is`(Items.FIRE_CHARGE)
        else -> stack.`is`(Items.FLINT_AND_STEEL) || stack.`is`(Items.FIRE_CHARGE)
    }

    companion object {
        private const val JUNK_BONUS = 10_000

        // Inventory menu slots: 9 to 35 are the main inventory.
        private const val MAIN_START = 9
        private const val MAIN_END = 35

        /** Stands for the offhand where a hotbar slot would go. */
        const val OFFHAND = Inventory.SLOT_OFFHAND
    }
}
