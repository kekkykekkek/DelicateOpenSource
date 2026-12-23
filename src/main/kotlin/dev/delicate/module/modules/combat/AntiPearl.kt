package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ActionScheduler
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.entity.ProjectileSync
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil

/** Stops an enemy's ender pearl by putting a block in its flight path. */
class AntiPearl :
    Module(
        name = "AntiPearl",
        description = "Places a block in the path of an enemy's ender pearl so they land short",
        category = Category.COMBAT,
    ) {
    private val range = float("Range", "How close the thrower must be", 8f, 3f, 16f)
    private val escaping =
        bool("Escaping Only", "Only stop pearls that would land further from you than the thrower is now", true)
    private val airPlace =
        bool("Air Place", "Place with nothing beside the block, as 2b2t allows; stock Grim cancels it", false)
    private val lead =
        int("Lead", "Extra ticks of head start on top of your ping, for the server's view of the pearl", 1, 0, 5)

    /** Pearls already answered. */
    private val handled = HashSet<Int>()

    override fun onEnable() {
        handled.clear()
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            tick(player, level)
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        ActionScheduler.cancel(this)
        handled.clear()
    }

    private fun tick(
        player: LocalPlayer,
        level: ClientLevel,
    ) {
        if (ActionScheduler.hasPending(this)) return
        val slot = blockSlot(player)
        if (slot == -1) return

        val minTicks = ceil(NetworkModel.rttMs() / NetworkModel.tickMs()).toInt() + AIM_TICKS + lead.value
        val reach = range.value.toDouble()

        for (pearl in level.entitiesForRendering()) {
            if (pearl !is ThrownEnderpearl || !pearl.isAlive || pearl.id in handled) continue
            val thrower = pearl.owner as? Player ?: continue
            if (thrower === player || FriendManager.isFriend(thrower.uuid)) continue
            if (thrower.distanceToSqr(player) > reach * reach) continue

            val target = interception(level, player, pearl, thrower, minTicks) ?: continue
            handled.add(pearl.id)
            BlockPlacer.submit(
                owner = this,
                target = target,
                mode = PlaceMode.STRICT,
                priority = CombatPriority.BLOCKER,
                silentSlot = slot,
            )
            return
        }
        handled.removeIf { id -> level.getEntity(id)?.isAlive != true }
    }

    /** The first cell on the pearl's path we can fill before it gets there. */
    private fun interception(
        level: Level,
        player: LocalPlayer,
        pearl: ThrownEnderpearl,
        thrower: Player,
        minTicks: Int,
    ): PlacementTarget? {
        val cells = ArrayList<Pair<Int, BlockPos>>()
        var pos = ProjectileSync.position(pearl)
        var motion = pearl.deltaMovement
        var landing: Vec3? = null

        for (tick in 1..MAX_TICKS) {
            // Thrown items take gravity and drag before they move.
            motion = motion.add(0.0, -GRAVITY, 0.0).scale(DRAG)
            var next = pos.add(motion)
            val hit = level.clip(ClipContext(pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, pearl))
            if (hit.type == HitResult.Type.BLOCK) next = hit.location
            collectCells(pos, next, tick, cells)
            if (hit.type == HitResult.Type.BLOCK) {
                landing = next
                break
            }
            pos = next
            if (pos.y < level.minY) break
        }

        if (escaping.value) {
            val end = landing ?: pos
            if (end.distanceToSqr(player.position()) <= thrower.distanceToSqr(player)) return null
        }

        for ((tick, cell) in cells) {
            if (tick < minTicks) continue
            if (!player.isWithinBlockInteractionRange(cell, 0.0)) continue
            val target =
                BlockPlacer.resolve(level, player, cell)
                    ?: if (airPlace.value) BlockPlacer.resolveAir(level, player, cell, BlockPlacer.defaultAirClick()) else null
            if (target != null && target.hit.distanceTo(player.getEyePosition()) <= player.blockInteractionRange() - HIT_MARGIN) return target
        }
        return null
    }

    /** Cells the segment passes through, sampled finely enough for a 0.25-wide pearl. */
    private fun collectCells(
        from: Vec3,
        to: Vec3,
        tick: Int,
        out: MutableList<Pair<Int, BlockPos>>,
    ) {
        val steps = (from.distanceTo(to) / SAMPLE_STEP).toInt().coerceAtLeast(1)
        for (i in 1..steps) {
            val cell = BlockPos.containing(from.lerp(to, i.toDouble() / steps))
            if (out.none { it.second == cell }) out.add(tick to cell)
        }
    }

    /** Obsidian first, then any full block that stays put. */
    private fun blockSlot(player: LocalPlayer): Int {
        val obsidian = InventoryManager.findHotbarSlot(Items.OBSIDIAN, Items.CRYING_OBSIDIAN)
        if (obsidian != -1) return obsidian
        val level = player.level()
        return InventoryManager.findHotbarSlot { stack ->
            val block = (stack.item as? BlockItem)?.block ?: return@findHotbarSlot false
            block !is FallingBlock && block !is EntityBlock && block.defaultBlockState().isCollisionShapeFullBlock(level, BlockPos.ZERO)
        }
    }

    private companion object {
        /** Strict placement aims one tick and clicks the next. */
        const val AIM_TICKS = 1

        const val GRAVITY = 0.03
        const val DRAG = 0.99
        const val MAX_TICKS = 60
        const val SAMPLE_STEP = 0.2

        /** Grim measures reach along the look, to the click point. */
        const val HIT_MARGIN = 0.05
    }
}
