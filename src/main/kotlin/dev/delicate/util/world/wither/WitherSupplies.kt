package dev.delicate.util.world.wither

import dev.delicate.module.modules.player.AutoNameTag
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.world.portal.PortalSupplies
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.EndCrystalItem
import net.minecraft.world.item.EnderpearlItem
import net.minecraft.world.item.FireworkRocketItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** What withers are built from: soul sand or soul soil, wither skulls and renamed name tags, and bringing them down to the hotbar. */
object WitherSupplies {
    /** Soul sand and skulls one wither takes. */
    const val BODY = 4
    const val HEADS = 3

    fun isBody(stack: ItemStack): Boolean = stack.`is`(Items.SOUL_SAND) || stack.`is`(Items.SOUL_SOIL)

    fun isHead(stack: ItemStack): Boolean = stack.`is`(Items.WITHER_SKELETON_SKULL)

    /** How many [wanted] items the hotbar and inventory hold. The offhand is left out, since nothing is placed from it. */
    fun count(
        player: LocalPlayer,
        wanted: (ItemStack) -> Boolean,
    ): Int {
        var total = 0
        for (i in 0 until INVENTORY_SIZE) {
            val stack = player.inventory.getItem(i)
            if (wanted(stack)) total += stack.count
        }
        return total
    }

    /** The held slot when it fits, else the fullest matching hotbar slot. */
    fun hotbarSlot(
        player: LocalPlayer,
        wanted: (ItemStack) -> Boolean,
    ): Int? = PortalSupplies.hotbarSlot(player, wanted)

    /** How many more withers the materials make, name tags counted when [naming]. */
    fun withersLeft(
        player: LocalPlayer,
        naming: Boolean,
    ): Int {
        val left = minOf(count(player, ::isBody) / BODY, count(player, ::isHead) / HEADS)
        return if (naming) minOf(left, count(player, AutoNameTag::isRenamedTag)) else left
    }

    /**
     * Swaps a stack of [what] from the inventory into the hotbar when [refill] allows. Returns what to wait for: why it
     * can't, or that the stack is moving (Grim's `MultiActionsC` may need a still tick first).
     */
    fun fetch(
        player: LocalPlayer,
        wanted: (ItemStack) -> Boolean,
        what: String,
        refill: Boolean,
    ): String {
        if (!refill) return "Put $what in your hotbar, or turn on Refill Hotbar."

        val menu = player.inventoryMenu
        val source = (MAIN_START..MAIN_END).firstOrNull { wanted(menu.getSlot(it).item) } ?: return "Put $what in your hotbar."
        val destination = spareHotbarSlot(player)
        if (destination == -1) return "Free a hotbar slot for $what."

        val gameMode = Minecraft.getInstance().gameMode
        if (gameMode != null && InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.PAUSE)) {
            // A swap is one click, and whatever was in the hotbar slot goes where the stack came from.
            gameMode.handleContainerInput(menu.containerId, source, destination, ContainerInput.SWAP, player)
        }
        return "Moving $what to your hotbar."
    }

    /** An empty hotbar slot, else one holding nothing worth keeping to hand (see [keeps]). -1 for none. */
    private fun spareHotbarSlot(player: LocalPlayer): Int {
        val inventory = player.inventory
        val held = InventoryManager.heldSlot()
        for (i in 0..8) {
            if (inventory.getItem(i).isEmpty && i != held) return i
        }
        for (i in 8 downTo 0) {
            if (i == inventory.selectedSlot || i == held) continue

            if (!keeps(inventory.getItem(i))) return i
        }
        return -1
    }

    /**
     * What a refill never pushes out of the hotbar: any block, crystals, pearls and rockets, anything with durability,
     * food, potions, totems and name tags.
     */
    private fun keeps(stack: ItemStack): Boolean {
        val item = stack.item
        if (item is BlockItem || item is EndCrystalItem || item is EnderpearlItem || item is FireworkRocketItem) return true
        if (stack.`is`(Items.TOTEM_OF_UNDYING) || stack.`is`(Items.NAME_TAG)) return true
        return stack.has(DataComponents.FOOD) || stack.has(DataComponents.TOOL) || stack.has(DataComponents.MAX_DAMAGE) ||
            stack.has(DataComponents.POTION_CONTENTS)
    }

    /** Hotbar and main inventory, the stacks a click or a refill can use. */
    private const val INVENTORY_SIZE = 36

    /** Inventory menu slots 9 to 35 are the main inventory. */
    private const val MAIN_START = 9
    private const val MAIN_END = 35
}
