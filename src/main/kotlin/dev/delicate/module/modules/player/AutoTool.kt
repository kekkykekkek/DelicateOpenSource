package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningMath
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.tags.BlockTags
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult

/** Holds the fastest tool for the block you are breaking, and only while you break it. */
class AutoTool :
    Module(
        name = "AutoTool",
        description = "Switches to the best tool while you mine",
        category = Category.PLAYER,
    ) {
    private val prefer =
        enum(
            "Prefer",
            listOf("Speed", "Silk Touch", "Fortune"),
            0,
            "Among tools that harvest the block, take one with this enchantment even if another is faster",
        )
    private val silkChests = bool("Silk Ender Chests", "Take a silk touch tool for an ender chest, so it drops itself and not obsidian", true)
    private val fortuneOres = bool("Fortune Ores", "Take a fortune tool for ores, whatever Prefer says", true)
    private val minDurability =
        int("Min Durability", "Skip tools with this many uses left or fewer, so a switch never finishes one off", 5, 0, 64)
    private val returnSlot = bool("Return", "Go back to the slot you were holding once you stop mining", true)
    private val returnDelay = int("Return Delay", "Ticks to keep the tool after the last block, so mining a row does not flick", 4, 0, 40)
    private val pauseSneaking = bool("Pause Sneaking", "Leave the hand alone while sneaking", false)

    private var lastDestroyTick = Int.MIN_VALUE
    private var holding = false

    override fun onEnable() {
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            if (!holding) return@onEvent
            if (event.mc.gameMode?.isDestroying == true) lastDestroyTick = player.tickCount
            if (player.tickCount - lastDestroyTick > returnDelay.value) release()
        }
    }

    override fun onDisable() = release()

    private fun release() {
        holding = false
        InventoryManager.releaseSlot(this)
    }

    private fun beforeDestroy(pos: BlockPos) {
        val player = mc.player ?: return
        val level = mc.level ?: return
        if (player.abilities.instabuild || player.isUsingItem) return
        if (pauseSneaking.value && player.isShiftKeyDown) return
        // Your own mining only: the attack key held on this very block.
        if (!mc.options.keyAttack.isDown) return
        if ((mc.hitResult as? BlockHitResult)?.blockPos != pos) return

        val state = level.getBlockState(pos)
        if (state.isAir) return

        val inventory = player.inventory
        val wanted = enchantmentFor(state)
        var bestSlot = -1
        var bestProgress = 0f
        var preferredSlot = -1
        var preferredProgress = 0f

        for (slot in 0..8) {
            val stack = inventory.getItem(slot)
            if (!usable(stack)) continue
            val progress = MiningMath.progressWith(player, level, pos, state, stack)
            if (progress > bestProgress) {
                bestProgress = progress
                bestSlot = slot
            }
            if (wanted != null && progress > preferredProgress && stack.isCorrectToolForDrops(state) && level(stack, wanted) > 0) {
                preferredProgress = progress
                preferredSlot = slot
            }
        }

        val slot = if (preferredSlot != -1) preferredSlot else bestSlot
        if (slot == -1) return

        val current = inventory.selectedSlot
        if (slot != current && preferredSlot == -1) {
            // Only move when it actually helps; a tie keeps what is in hand.
            val inHand = inventory.getItem(current)
            val held = if (usable(inHand)) MiningMath.progressWith(player, level, pos, state, inHand) else 0f
            if (bestProgress <= held * 1.0001f) return
        }

        lastDestroyTick = player.tickCount
        if (returnSlot.value) {
            holding = true
            InventoryManager.requestSlot(this, slot, SLOT_PRIORITY)
            InventoryManager.resolve()
        } else {
            InventoryManager.select(slot)
        }
    }

    private fun usable(stack: ItemStack): Boolean {
        if (!stack.isDamageableItem || stack.maxDamage <= 0) return true
        return stack.maxDamage - stack.damageValue > minDurability.value
    }

    /** The block's own rule first, then Prefer. */
    private fun enchantmentFor(state: BlockState): ResourceKey<Enchantment>? = when {
        silkChests.value && state.`is`(Blocks.ENDER_CHEST) -> Enchantments.SILK_TOUCH
        fortuneOres.value && (state.block in ORES || ORE_TAGS.any { state.`is`(it) }) -> Enchantments.FORTUNE
        prefer.value == 1 -> Enchantments.SILK_TOUCH
        prefer.value == 2 -> Enchantments.FORTUNE
        else -> null
    }

    private fun level(
        stack: ItemStack,
        key: ResourceKey<Enchantment>,
    ): Int {
        val level = mc.level ?: return 0
        return level
            .registryAccess()
            .lookupOrThrow(Registries.ENCHANTMENT)
            .get(key)
            .map { EnchantmentHelper.getItemEnchantmentLevel(it, stack) }
            .orElse(0)
    }

    companion object {
        private const val SLOT_PRIORITY = 5

        /** Vanilla has block tags for these three only; every server sends them. */
        private val ORE_TAGS = listOf(BlockTags.IRON_ORES, BlockTags.COPPER_ORES, BlockTags.GOLD_ORES)

        /** The rest of the ores fortune multiplies; ancient debris is left out because it does nothing there. */
        private val ORES =
            setOf(
                Blocks.COAL_ORE,
                Blocks.DEEPSLATE_COAL_ORE,
                Blocks.REDSTONE_ORE,
                Blocks.DEEPSLATE_REDSTONE_ORE,
                Blocks.LAPIS_ORE,
                Blocks.DEEPSLATE_LAPIS_ORE,
                Blocks.DIAMOND_ORE,
                Blocks.DEEPSLATE_DIAMOND_ORE,
                Blocks.EMERALD_ORE,
                Blocks.DEEPSLATE_EMERALD_ORE,
                Blocks.NETHER_QUARTZ_ORE,
            )

        /** From `startDestroyBlock`/`continueDestroyBlock` HEAD, before the dig packet is built. */
        @JvmStatic
        fun onDestroyBlock(pos: BlockPos) {
            val module = ModuleManager.get<AutoTool>() ?: return
            if (module.enabled) module.beforeDestroy(pos)
        }
    }
}
