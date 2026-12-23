package dev.delicate.util.world.portal

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.BaseEntityBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.IceBlock
import net.minecraft.world.level.block.TntBlock

/** What AutoPortal builds with, and where you carry it. */
object PortalSupplies {
    fun isObsidian(stack: ItemStack): Boolean = stack.`is`(Items.OBSIDIAN)

    /** A full, steady block that won't fall, melt, blow up or hold anything: safe to stand on and dig back out. */
    fun isThrowaway(stack: ItemStack): Boolean {
        if (stack.isEmpty) return false

        val block = (stack.item as? BlockItem)?.block ?: return false
        if (block === Blocks.OBSIDIAN || block === Blocks.CRYING_OBSIDIAN || block in unsteady) return false
        if (block is FallingBlock || block is BaseEntityBlock || block is TntBlock || block is IceBlock) return false

        val level = Minecraft.getInstance().level ?: return false
        return Block.isShapeFullBlock(block.defaultBlockState().getCollisionShape(level, BlockPos.ZERO))
    }

    fun isJunk(stack: ItemStack): Boolean = (stack.item as? BlockItem)?.block in junk

    /** The held slot when it fits, else the fullest matching hotbar slot. */
    fun hotbarSlot(
        player: LocalPlayer,
        wanted: (ItemStack) -> Boolean,
    ): Int? {
        val inventory = player.inventory
        if (wanted(inventory.getItem(inventory.selectedSlot))) return inventory.selectedSlot

        var best: Int? = null
        var bestCount = 0
        for (i in 0..8) {
            val stack = inventory.getItem(i)
            if (!wanted(stack) || stack.count <= bestCount) continue

            best = i
            bestCount = stack.count
        }
        return best
    }

    /** How many [wanted] items you carry, offhand included. */
    fun count(
        player: LocalPlayer,
        wanted: (ItemStack) -> Boolean,
    ): Int {
        val inventory = player.inventory
        var total = 0
        for (i in 0 until MAIN_SIZE) {
            val stack = inventory.getItem(i)
            if (wanted(stack)) total += stack.count
        }
        if (wanted(player.offhandItem)) total += player.offhandItem.count
        return total
    }

    private val junk: Set<Block> by lazy {
        setOf(
            Blocks.NETHERRACK,
            Blocks.COBBLESTONE,
            Blocks.COBBLED_DEEPSLATE,
            Blocks.DIRT,
            Blocks.STONE,
            Blocks.DEEPSLATE,
            Blocks.ANDESITE,
            Blocks.DIORITE,
            Blocks.GRANITE,
            Blocks.TUFF,
            Blocks.BLACKSTONE,
            Blocks.BASALT,
            Blocks.END_STONE,
            Blocks.SOUL_SOIL,
        )
    }

    /** Full blocks that are still bad to stand on: slime bounces you and magma burns. */
    private val unsteady: Set<Block> by lazy { setOf(Blocks.SLIME_BLOCK, Blocks.MAGMA_BLOCK) }

    /** Hotbar plus main inventory, in `Inventory` slots. */
    private const val MAIN_SIZE = 36
}
