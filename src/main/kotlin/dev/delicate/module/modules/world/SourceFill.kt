package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.material.FluidIds

/** Plugs lava and water source blocks around you with a solid block. */
class SourceFill :
    Module(
        name = "SourceFill",
        description = "Plugs lava and water sources around you with blocks",
        category = Category.WORLD,
    ) {
    private val lava = bool("Lava", "Fill lava sources", true)
    private val water = bool("Water", "Fill water sources", false)
    private val radius = int("Radius", "How far around you to fill", 4, 1, 5)
    private val block = enum("Block", listOf("Netherrack", "Cobblestone", "Obsidian", "Any"), 0, "What to fill with; Any uses whatever full block is in the hotbar")
    private val mode = enum("Mode", listOf("Strict", "Packet"), 0, "Strict turns to each spot first; Packet does not")
    private val delay = int("Delay", "Milliseconds between placements", 80, 0, 1000)

    private val timer = Timer()

    override fun onEnable() {
        timer.reset()
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent
            if (!timer.passed(delay.value.toLong())) return@onEvent
            val slot = findSlot() ?: return@onEvent release()
            val target = nextSource(world, player) ?: return@onEvent release()
            place(world, player, target, slot)
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
    }

    /** The nearest reachable source with a solid neighbour to place against. */
    private fun nextSource(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val base = player.blockPosition()
        val r = radius.value
        var best: BlockPos? = null
        var bestDist = Double.MAX_VALUE
        for (pos in BlockPos.betweenClosed(base.offset(-r, -r, -r), base.offset(r, r, r))) {
            val fluid = world.getFluidState(pos)
            if (!fluid.isSource) continue
            val wanted = (lava.value && fluid.`is`(FluidIds.LAVA)) || (water.value && fluid.`is`(FluidIds.WATER))
            if (!wanted || !player.isWithinBlockInteractionRange(pos, 0.0)) continue
            if (BlockPlacer.resolve(world, player, pos) == null) continue
            val d = pos.distToCenterSqr(player.x, player.y, player.z)
            if (d < bestDist) {
                bestDist = d
                best = pos.immutable()
            }
        }
        return best
    }

    private fun place(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
        slot: Int,
    ) {
        val placement = BlockPlacer.resolve(world, player, pos) ?: return
        if (mode.value == 1) {
            InventoryManager.swap(slot) {
                BlockPlacer.submit(owner = this, target = placement, hand = InteractionHand.MAIN_HAND, mode = PlaceMode.PACKET, priority = ROTATION_PRIORITY)
                BlockPlacer.restoreLook()
            }
            timer.reset()
            return
        }
        if (ActionScheduler.hasPending(this)) return
        BlockPlacer.submit(
            owner = this,
            target = placement,
            hand = InteractionHand.MAIN_HAND,
            mode = PlaceMode.STRICT,
            priority = ROTATION_PRIORITY,
            silentSlot = slot,
            onPlaced = { timer.reset() },
        )
    }

    private fun findSlot(): Int? {
        val wanted =
            when (block.value) {
                0 -> Blocks.NETHERRACK
                1 -> Blocks.COBBLESTONE
                2 -> Blocks.OBSIDIAN
                else -> null
            }
        val slot =
            InventoryManager.findHotbarSlot { stack ->
                val item = stack.item as? BlockItem ?: return@findHotbarSlot false
                if (wanted != null) {
                    item.block == wanted
                } else {
                    item.block.defaultBlockState().isCollisionShapeFullBlock(mc.level ?: return@findHotbarSlot false, BlockPos.ZERO)
                }
            }
        return if (slot == -1) null else slot
    }

    private companion object {
        const val ROTATION_PRIORITY = 20
    }
}
