package dev.delicate.util.world.highway

import dev.delicate.util.player.InventoryManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.tags.ItemTags
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.BaseEntityBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FallingBlock

/** What HighwayBuilder builds and digs with: building blocks, shulkers holding them, and tools still fit to use. */
class HighwayStock(
    private val cfg: HighwaySettings,
) {
    private val mc: Minecraft get() = Minecraft.getInstance()

    fun holdsBuildingBlocks(stack: ItemStack): Boolean {
        if (!stack.`is`(ItemTags.SHULKER_BOXES)) return false
        val contents = stack.get(DataComponents.CONTAINER) ?: return false
        return contents.nonEmptyItemCopyStream().anyMatch { isBuildingBlock(it) }
    }

    fun shulkerSlot(player: LocalPlayer): Int = (0 until MAIN_INVENTORY).firstOrNull { holdsBuildingBlocks(player.inventory.getItem(it)) } ?: -1

    fun shulkerHotbarSlot(player: LocalPlayer): Int = (0..8).firstOrNull { holdsBuildingBlocks(player.inventory.getItem(it)) } ?: -1

    fun countItem(
        player: LocalPlayer,
        item: Item,
    ): Int {
        var total = 0
        for (i in 0 until MAIN_INVENTORY) {
            val stack = player.inventory.getItem(i)
            if (stack.`is`(item)) total += stack.count
        }
        return total
    }

    fun hasFreeSlot(player: LocalPlayer): Boolean = (0 until MAIN_INVENTORY).any { player.inventory.getItem(it).isEmpty }

    fun canMerge(
        player: LocalPlayer,
        stack: ItemStack,
    ): Boolean = (0 until MAIN_INVENTORY).any {
        val held = player.inventory.getItem(it)
        ItemStack.isSameItemSameComponents(held, stack) && held.count < held.maxStackSize
    }

    /** Moves the first main-inventory stack matching [wanted] into a free, or failing that a building-block, hotbar slot. */
    fun pullIntoHotbar(
        player: LocalPlayer,
        wanted: (ItemStack) -> Boolean,
    ) {
        if (player.containerMenu !== player.inventoryMenu) return
        val source = (MAIN_SLOT_START..MAIN_SLOT_END).firstOrNull { wanted(player.inventoryMenu.getSlot(it).item) } ?: return
        val target =
            (0..8).firstOrNull { player.inventory.getItem(it).isEmpty }
                ?: (0..8).firstOrNull { isBuildingBlock(player.inventory.getItem(it)) }
                ?: LAST_HOTBAR
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.PAUSE)) return
        mc.gameMode?.handleContainerInput(player.inventoryMenu.containerId, source, target, ContainerInput.SWAP, player)
    }

    enum class Refill {
        /** Nothing to pull: no blocks in the inventory, no free hotbar slot, or a screen is open. */
        NONE,

        /** A pull is possible but the click is waiting for its quiet tick. */
        WAITING,

        /** The click went out. */
        CLICKED,
    }

    fun pullBlocksIntoHotbar(player: LocalPlayer): Refill {
        // The slot indices below only mean what they should inside sync id zero.
        if (player.containerMenu !== player.inventoryMenu) return Refill.NONE

        val handler = player.inventoryMenu
        val interaction = mc.gameMode ?: return Refill.NONE

        var source = -1
        for (slot in MAIN_SLOT_START..MAIN_SLOT_END) {
            if (isBuildingBlock(handler.getSlot(slot).item)) {
                source = slot
                break
            }
        }
        if (source == -1) return Refill.NONE

        var destination = -1
        for (i in 0..8) {
            if (player.inventory.getItem(i).isEmpty) {
                destination = HOTBAR_SLOT_START + i
                break
            }
        }
        if (destination == -1) return Refill.NONE

        // Pause movement a tick before clicking (Grim `MultiActionsC`).
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.PAUSE)) return Refill.WAITING

        interaction.handleContainerInput(handler.containerId, source, 0, ContainerInput.PICKUP, player)
        interaction.handleContainerInput(handler.containerId, destination, 0, ContainerInput.PICKUP, player)

        if (!handler.carried.isEmpty) {
            interaction.handleContainerInput(handler.containerId, source, 0, ContainerInput.PICKUP, player)
        }

        return Refill.CLICKED
    }

    fun countBlocks(player: LocalPlayer): Int {
        var total = 0
        val inventory = player.inventory

        for (i in 0 until inventory.containerSize) {
            val stack = inventory.getItem(i)
            if (isBuildingBlock(stack)) total += stack.count
        }

        return total
    }

    fun buildingSlot(
        player: LocalPlayer,
        preferObsidian: Boolean = cfg.obsidianFirst.value,
    ): Int? {
        var best: Int? = null
        var bestScore = -1

        for (i in 0..8) {
            val stack = player.inventory.getItem(i)
            if (!isBuildingBlock(stack)) continue

            val bonus = if (preferObsidian && stack.`is`(Blocks.OBSIDIAN.asItem())) OBSIDIAN_BONUS else 0
            val score = stack.count + bonus

            if (score > bestScore) {
                bestScore = score
                best = i
            }
        }

        return best
    }

    fun slotOf(
        player: LocalPlayer,
        block: Block,
    ): Int {
        for (i in 0..8) {
            val item = player.inventory.getItem(i).item
            if (item is BlockItem && item.block === block) return i
        }
        return -1
    }

    fun wantedFloorBlock(player: LocalPlayer): Block? {
        if (!cfg.buildFloor.value) return null

        return when (cfg.floorMaterial.value) {
            0 -> if (slotOf(player, Blocks.OBSIDIAN) >= 0) Blocks.OBSIDIAN else null

            1 -> {
                val slot = buildingSlot(player) ?: return null
                (player.inventory.getItem(slot).item as? BlockItem)?.block
            }

            else -> null
        }
    }

    fun floorSlot(player: LocalPlayer): Int? {
        val wanted = wantedFloorBlock(player)
        if (wanted != null) {
            val slot = slotOf(player, wanted)
            if (slot >= 0) return slot
        }

        return buildingSlot(player)
    }

    fun isBuildingBlock(stack: ItemStack): Boolean {
        if (stack.isEmpty) return false

        val item = stack.item
        if (item !is BlockItem) return false

        val block = item.block
        if (block is FallingBlock || block is BaseEntityBlock) return false

        val world = mc.level ?: return false
        return Block.isShapeFullBlock(block.defaultBlockState().getCollisionShape(world, BlockPos.ZERO))
    }

    fun usableTool(
        stack: ItemStack,
        silkTouchOk: Boolean,
    ): Boolean {
        if (!silkTouchOk && stack.enchantments.keySet().any { it.`is`(Enchantments.SILK_TOUCH) }) return false
        if (cfg.saveTools.value <= 0 || !stack.isDamageableItem) return true
        return (stack.maxDamage - stack.damageValue) * PERCENT > cfg.saveTools.value * stack.maxDamage
    }

    companion object {
        /** Hotbar plus main inventory, in `Inventory` slots. */
        const val MAIN_INVENTORY = 36

        private const val PERCENT = 100
        private const val OBSIDIAN_BONUS = 1000
        private const val LAST_HOTBAR = 8
        private const val MAIN_SLOT_START = 9
        private const val MAIN_SLOT_END = 35
        private const val HOTBAR_SLOT_START = 36
    }
}
