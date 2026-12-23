package dev.delicate.util.combat.crystal

import dev.delicate.module.modules.combat.CityPicker
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.FastBreakModel
import dev.delicate.util.anticheat.ServerTicks
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningMath
import dev.delicate.util.player.PacketDig
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import kotlin.math.ceil

/**
 * Base Place's Dig Floor. A crystal level with a target's feet does about three times as much as one by their legs, so
 * a floor block beside them is mined out for the base. Digs only what breaks within [FloorOpening.QUICK_TICKS] ticks,
 * never a crystal base or the floor under the player, and claims the block (CombatCoordinator.opening).
 */
class FloorDig(
    private val cfg: CrystalSettings,
) {
    /** The dig's own key for its aim and tool: AutoCrystal's crystal aims and base placements are not the dig's. */
    private val owner = Any()
    private val dig = PacketDig(owner, CombatPriority.CITY, SLOT_PRIORITY)
    private val clock = ServerTicks()
    private var tick = 0

    /** The floor block being opened, claimed after its STOP too until it reads air or [AIR_WAIT_TICKS] pass. */
    private var opening: BlockPos? = null
    private var stoppedAt = -1

    /** Tick the floor block was taken on: a dig that cannot START within a quick dig's time lets it go. */
    private var begunAt = -1

    private class Tool(
        val slot: Int,
        val delta: Float,
        val ticks: Int,
    )

    /**
     * A tick, from AutoCrystal's: [target] its target, [best] the spot it settled on (null, or one needing obsidian,
     * when no base is ready), [score] its scoring of a base at a cell. Returns whether a floor block is being opened.
     */
    fun tick(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
        best: CrystalSpots.Spot?,
        score: (BlockPos) -> CrystalSpots.Spot?,
    ): Boolean {
        tick = clock.advance()
        opening?.let { return keepOpening(player, world, it) }
        if (!cfg.basePlace.value || !cfg.digFloor.value) return false
        if (best != null && best.kind != CrystalSpots.SpotKind.OBSIDIAN) return false
        // A base below their feet is already on offer (an opening in the floor): that is Base Place's to take, with no dig.
        if (best != null && best.pos.y < BlockPos.containing(target.x, target.y, target.z).y) return false
        // The server keeps one dig: one of ours under way, SpeedMine's or AutoCity's, goes first.
        if (CombatCoordinator.ownDigActive() || CombatCoordinator.openingPending()) return false
        // Base Place takes its obsidian from the hotbar: without it, a dug floor is a hole and nothing more.
        if (InventoryManager.findHotbarSlot(Items.OBSIDIAN) < 0) return false
        val pos =
            FloorOpening.choose(player, world, target, cfg.minPlaceDamage.value, cfg.legacyPlace.value, REACH) { usable(player, world, it) }
                ?: return false
        // Worth it by AutoCrystal's own scoring of the base it opens, against the base by their legs.
        val spot = score(pos) ?: return false
        if (best != null && spot.damage <= best.damage) return false
        toolFor(player, world, pos) ?: return false
        opening = pos
        stoppedAt = -1
        begunAt = tick
        dig.begin(player, world, pos)
        return keepOpening(player, world, pos)
    }

    private fun keepOpening(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (world.getBlockState(pos).canBeReplaced()) {
            finish()
            return false
        }
        if (stoppedAt >= 0) {
            // The STOP is out: the base waits for the server's air, which comes a round trip later.
            if (tick - stoppedAt > AIR_WAIT_TICKS) {
                finish()
                return false
            }
            CombatCoordinator.opening(owner, pos)
            return true
        }
        val tool = toolFor(player, world, pos)
        if (tool == null || !BlockBreaker.canBreak(world, player, pos)) {
            stop(player)
            return false
        }
        // The server keeps one dig. If another module's is under way it keeps it, and Base Place goes on without the
        // floor.
        if (!dig.started && (CombatCoordinator.ownDigActive() || tick - begunAt > FloorOpening.QUICK_TICKS)) {
            stop(player)
            return false
        }
        CombatCoordinator.opening(owner, pos)
        // The tool as Base Place's obsidian: on the server only unless Auto Swap is Normal, and in hand under experimental checks, as AutoCity's.
        val quiet = cfg.autoSwap.value != CrystalSettings.SWAP_NORMAL && !AntiCheatConfig.experimental
        if (dig.step(player, world, tick, tool.slot, tool.delta, tool.ticks, cfg.rotate.value, ROTATE_SPEED, quiet) == PacketDig.Step.STOPPED) {
            stoppedAt = tick
        }
        return true
    }

    /** Another START took the server's dig: ours starts over. */
    fun onStart(pos: BlockPos) {
        if (dig.started && pos != opening) dig.lose()
    }

    /** Drops the dig, telling the server, and lets go of the tool, the aim and the claim. */
    fun stop(player: LocalPlayer) {
        if (opening == null) return
        dig.abort(player, true)
        finish()
    }

    /** Forgets the dig without a word to the server, as on a world change. */
    fun reset() = finish()

    private fun finish() {
        // The tool and the aim go with the dig: a hold left behind keeps forcing the slot every tick, AutoCrystal on or off.
        dig.restore()
        RotationManager.withdraw(owner)
        opening = null
        stoppedAt = -1
        dig.clear()
        CombatCoordinator.release(owner)
    }

    /** In reach, not a blast-proof block, and not the floor under the player or a block they stand in. */
    private fun usable(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (!player.isWithinBlockInteractionRange(pos, 0.0) || CityPicker.isCityBlock(world.getBlockState(pos))) return false
        val box = player.boundingBox
        val under = pos.x + 1.0 > box.minX && pos.x < box.maxX && pos.z + 1.0 > box.minZ && pos.z < box.maxZ
        return !(under && pos.y + 1.0 >= box.minY - 1.0 && pos.y < box.maxY)
    }

    /** The fastest hotbar tool for the block, or the hand, when it breaks it quickly enough to wait for. */
    private fun toolFor(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
    ): Tool? {
        val state = world.getBlockState(pos)
        val slot = InventoryManager.findBestToolSlot(state)
        val delta = if (slot >= 0) MiningMath.progressWith(player, world, pos, state, player.inventory.getItem(slot)) else state.getDestroyProgress(player, world, pos)
        if (delta <= 0f) return null
        val ticks = maxOf(ceil(1f / delta).toInt(), FastBreakModel.minFinishTicks(delta.toDouble()))
        return if (ticks <= FloorOpening.QUICK_TICKS) Tool(slot, delta, ticks) else null
    }

    private companion object {
        /** Floor blocks right beside the target only: a dig further out pauses AutoCrystal (Pause Mining) as a dig elsewhere. */
        const val REACH = 1
        const val SLOT_PRIORITY = 15
        const val ROTATE_SPEED = 180f

        /** Ticks after the STOP the claim waits for the server's air. */
        const val AIR_WAIT_TICKS = 10
    }
}
