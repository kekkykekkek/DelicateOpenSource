package dev.delicate.util.world.highway

import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningDriver
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.ShulkerBoxMenu
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.roundToInt

/**
 * HighwayBuilder's restock: places, empties and mines back a shulker of building blocks, or mines ender chests for
 * obsidian, one step at a time.
 */
class HighwaySupply(
    private val owner: Any,
    private val cfg: HighwaySettings,
    private val course: HighwayCourse,
    private val stock: HighwayStock,
    private val driver: MiningDriver,
    private val rotationPriority: Int,
    private val announce: (String) -> Unit,
    /** Walks toward a drop, by its offset from the player. */
    private val walkToward: (Double, Double) -> Unit,
) {
    private enum class Step { NONE, PLACE, OPEN, TAKE, MINE, COLLECT }

    private val mc: Minecraft get() = Minecraft.getInstance()

    private var step = Step.NONE
    private var echest = false
    private var cell: BlockPos? = null
    private var ticks = 0
    private var openCooldown = 0

    /** A restock that failed this run: the build halts on low blocks instead of trying again. */
    private var failed = false

    /** A restock is under way and has the tick. */
    val busy: Boolean get() = step != Step.NONE

    /** A new build: nothing under way and nothing failed yet. */
    fun reset() {
        step = Step.NONE
        cell = null
        failed = false
    }

    /** Lets go of the restock where it stands, as the module stops. */
    fun drop() {
        step = Step.NONE
    }

    fun tickCooldown() {
        if (openCooldown > 0) openCooldown--
    }

    fun start(
        world: Level,
        player: LocalPlayer,
    ) {
        if (failed) return
        val echest =
            cfg.mineEnderChests.value &&
                stock.countItem(player, Items.OBSIDIAN) < cfg.obsidianLow.value &&
                stock.countItem(player, Items.ENDER_CHEST) > cfg.keepEnderChests.value &&
                stock.hasFreeSlot(player)
        val shulker =
            !echest && cfg.shulkerRestock.value && (cfg.buildFloor.value || cfg.sealLiquids.value) &&
                stock.countBlocks(player) <= cfg.minBlocks.value + RESTOCK_AHEAD &&
                stock.shulkerSlot(player) >= 0 && stock.hasFreeSlot(player)
        if (!echest && !shulker) return
        this.echest = echest
        cell = pickCell(world, player)
        if (cell == null) {
            failed = true
            announce("No room behind you to ${if (echest) "mine an ender chest" else "unpack a shulker"}.")
            return
        }
        step = Step.PLACE
        ticks = 0
        driver.stop()
        announce(if (echest) "Mining ender chests for obsidian." else "Restocking from a shulker.")
    }

    fun tick(
        world: Level,
        player: LocalPlayer,
    ) {
        val pos = cell ?: return end()
        ticks++
        if (ticks > SUPPLY_TIMEOUT) {
            failed = true
            if (player.containerMenu is ShulkerBoxMenu) player.closeContainer()
            announce("Supply step ${step.name.lowercase()} timed out at ${pos.x}, ${pos.y}, ${pos.z}.")
            return end()
        }
        when (step) {
            Step.PLACE -> supplyPlace(world, player, pos)
            Step.OPEN -> supplyOpen(world, player, pos)
            Step.TAKE -> supplyTake(player)
            Step.MINE -> supplyMine(world, player, pos)
            Step.COLLECT -> supplyCollect(world, player, pos)
            Step.NONE -> Unit
        }
    }

    private fun supplyPlace(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        val state = world.getBlockState(pos)
        if (state.`is`(Blocks.ENDER_CHEST) || state.block is ShulkerBoxBlock) {
            step = if (echest) Step.MINE else Step.OPEN
            ticks = 0
            return
        }
        if (ActionScheduler.hasPending(owner)) return
        val slot = if (echest) InventoryManager.findHotbarSlot(Items.ENDER_CHEST) else stock.shulkerHotbarSlot(player)
        if (slot < 0) {
            stock.pullIntoHotbar(player) { if (echest) it.`is`(Items.ENDER_CHEST) else stock.holdsBuildingBlocks(it) }
            return
        }
        val target = BlockPlacer.resolve(world, player, pos) ?: return
        BlockPlacer.submit(
            owner = owner,
            target = target,
            hand = InteractionHand.MAIN_HAND,
            mode = PlaceMode.STRICT,
            priority = rotationPriority,
            speed = cfg.rotationSpeed.value,
            silentSlot = slot,
        )
    }

    private fun supplyOpen(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        if (player.containerMenu is ShulkerBoxMenu) {
            step = Step.TAKE
            ticks = 0
            return
        }
        if (world.getBlockState(pos).block !is ShulkerBoxBlock) return end()
        val hit = Vec3.atCenterOf(pos).add(0.0, HALF, 0.0)
        val (yaw, pitch) = RotationUtil.rotationsTo(player.getEyePosition(), hit)
        RotationManager.submit(owner, yaw, pitch, rotationPriority, cfg.rotationSpeed.value)
        if (openCooldown > 0 || !RotationManager.isSettled(owner) || player.isShiftKeyDown) return
        mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, BlockHitResult(hit, Direction.UP, pos, false))
        openCooldown = OPEN_RETRY_TICKS
    }

    private fun supplyTake(player: LocalPlayer) {
        val menu = player.containerMenu as? ShulkerBoxMenu
        if (menu == null) {
            step = Step.OPEN
            return
        }
        if (!PacketLedger.canSend(PacketLedger.Category.INVENTORY)) return
        val source = (0 until SHULKER_SLOTS).firstOrNull { stock.isBuildingBlock(menu.getSlot(it).item) }
        if (source == null || (!stock.hasFreeSlot(player) && !stock.canMerge(player, menu.getSlot(source).item))) {
            player.closeContainer()
            step = Step.MINE
            ticks = 0
            return
        }
        mc.gameMode?.handleContainerInput(menu.containerId, source, 0, ContainerInput.QUICK_MOVE, player)
    }

    private fun supplyMine(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        if (world.getBlockState(pos).isAir) {
            driver.stop()
            step = Step.COLLECT
            ticks = 0
            return
        }
        // An ender chest broken with Silk Touch drops itself, not obsidian.
        driver.toolFilter = { stock.usableTool(it, silkTouchOk = !echest) }
        driver.setTarget(pos)
        driver.tick(world, player)
    }

    private fun supplyCollect(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        val drops = world.getEntitiesOfClass(ItemEntity::class.java, AABB(pos).inflate(DROP_RADIUS))
        if (drops.isNotEmpty() && ticks < COLLECT_TICKS) {
            // Drops behind you land out of pickup reach: walk over them.
            val drop = drops.minBy { it.distanceToSqr(player) }
            walkToward(drop.x - player.x, drop.z - player.z)
            return
        }
        val again =
            echest &&
                stock.countItem(player, Items.OBSIDIAN) < cfg.obsidianTarget.value &&
                stock.countItem(player, Items.ENDER_CHEST) > cfg.keepEnderChests.value &&
                stock.hasFreeSlot(player)
        if (again) {
            // Collecting walked onto the old cell, so the next chest needs a fresh one.
            cell = pickCell(world, player) ?: return end()
            step = Step.PLACE
            ticks = 0
        } else {
            end()
        }
    }

    private fun end() {
        step = Step.NONE
        cell = null
        driver.stop()
        RotationManager.withdraw(owner)
        InventoryManager.releaseSlot(owner)
    }

    /** A free cell just behind you on the finished road, with room above it for a shulker's lid. */
    private fun pickCell(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val lane = Mth.clamp(course.lateral(player.x, player.z).roundToInt(), course.lateralMin(), course.lateralMax())
        for (back in 1..2) {
            val base = course.columnBase(course.playerColumn(player) - back)
            for (offset in intArrayOf(0, -1, 1)) {
                val laneHere = lane + offset
                if (laneHere !in course.lateralMin()..course.lateralMax()) continue
                val cell = base.relative(course.side, laneHere).above()
                if (!world.getBlockState(cell).isAir || !BlockPlacer.canOccupy(world, cell)) continue
                if (!world.getBlockState(cell.above()).isAir) continue
                if (world.getBlockState(cell.below()).getCollisionShape(world, cell.below()).isEmpty) continue
                if (!player.isWithinBlockInteractionRange(cell, -REACH_SLACK)) continue
                return cell
            }
        }
        return null
    }

    private companion object {
        /** Blocks above Min Blocks at which a shulker restock begins, before the build would stop. */
        const val RESTOCK_AHEAD = 32
        const val SUPPLY_TIMEOUT = 400
        const val OPEN_RETRY_TICKS = 20
        const val COLLECT_TICKS = 60
        const val SHULKER_SLOTS = 27
        const val DROP_RADIUS = 2.5
        const val HALF = 0.5
        const val REACH_SLACK = 0.5
    }
}
