package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.item.FallingBlockEntity
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.AnvilBlock
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.phys.AABB

/** Drops anvils or sand onto a target from above. */
class AutoDrop :
    Module(
        name = "AutoDrop",
        description = "Drops anvils or sand on your target from as high as you can reach",
        category = Category.COMBAT,
    ) {
    private val range = float("Range", "How far a target may be", 5f, 2f, 7f)
    private val block =
        enum(
            "Block",
            listOf(BLOCK_ANVIL, BLOCK_SAND, BLOCK_ANY),
            0,
            "Anvil hurts by height, up to 40. Sand fills a holed target's feet, and a second one their head. Any takes whichever is in the hotbar",
        )
    private val holedOnly = bool("Holed Only", "Only drop on a target standing in a hole", false)
    private val minHeight = int("Min Height", "Lowest drop above the target's head, in blocks", 2, 1, 6)
    private val delay = int("Delay", "Milliseconds between drops", 400, 0, 2000)
    private val airPlace =
        bool("Air Place", "Place with nothing beside the block, as 2b2t allows; stock Grim cancels it", false)

    private val timer = Timer()

    override fun onEnable() {
        timer.reset()
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            tick(player, level)
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() = ActionScheduler.cancel(this)

    private fun tick(
        player: LocalPlayer,
        level: Level,
    ) {
        if (ActionScheduler.hasPending(this) || !timer.passed(delay.value.toLong())) return
        val slot = InventoryManager.findHotbarSlot(::accepts)
        if (slot == -1) return

        val target =
            TargetManager.query(TargetManager.Filter(range = range.value + REACH_SLACK, players = true, fakePlayers = true)) ?: return
        if (holedOnly.value && !Holes.isHole(level, target.blockPosition())) return
        if (falling(level, target)) return

        val placement = dropSpot(level, player, target) ?: return
        BlockPlacer.submit(
            owner = this,
            target = placement,
            mode = PlaceMode.STRICT,
            priority = CombatPriority.TRAP,
            silentSlot = slot,
            onPlaced = { timer.reset() },
        )
    }

    /** The highest reachable cell over the target with open air all the way down to their head. */
    private fun dropSpot(
        level: Level,
        player: LocalPlayer,
        target: LivingEntity,
    ): PlacementTarget? {
        val head = BlockPos.containing(target.x, target.boundingBox.maxY - HEAD_EPSILON, target.z)
        var best: PlacementTarget? = null
        for (height in 1..MAX_HEIGHT) {
            val cell = head.above(height)
            if (!level.getBlockState(cell).isAir) break
            if (height < minHeight.value || !player.isWithinBlockInteractionRange(cell, 0.0)) continue
            val placement =
                BlockPlacer.resolve(level, player, cell)
                    ?: if (airPlace.value) BlockPlacer.resolveAir(level, player, cell, BlockPlacer.defaultAirClick()) else null
            if (placement != null && clickInReach(player, placement)) best = placement
        }
        return best
    }

    /** Grim measures reach along the look, to the click point rather than the nearest corner. */
    private fun clickInReach(
        player: LocalPlayer,
        placement: PlacementTarget,
    ): Boolean = placement.hit.distanceTo(player.getEyePosition()) <= player.blockInteractionRange() - HIT_MARGIN

    /** A block already falling on the target: wait for it to land. */
    private fun falling(
        level: Level,
        target: LivingEntity,
    ): Boolean {
        val column = AABB(target.x - 0.5, target.y, target.z - 0.5, target.x + 0.5, target.y + MAX_HEIGHT + 2, target.z + 0.5)
        return level.getEntitiesOfClass(FallingBlockEntity::class.java, column).isNotEmpty()
    }

    private fun accepts(stack: ItemStack): Boolean {
        val gravity = (stack.item as? BlockItem)?.block as? FallingBlock ?: return false
        return when (block.current) {
            BLOCK_ANVIL -> gravity is AnvilBlock
            BLOCK_SAND -> gravity !is AnvilBlock
            else -> true
        }
    }

    private companion object {
        const val BLOCK_ANVIL = "Anvil"
        const val BLOCK_SAND = "Sand"
        const val BLOCK_ANY = "Any"

        const val MAX_HEIGHT = 8
        const val HEAD_EPSILON = 0.01
        const val REACH_SLACK = 2f
        const val HIT_MARGIN = 0.05
    }
}
