package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/**
 * Defends against enemy respawn anchors. Head Block fills the cell over your head, and an anchor already placed near
 * you gets obsidian where it cuts the blast most. An anchor that hurts the enemy more than you is taken for your own.
 */
class AntiAnchor :
    Module(
        name = "AntiAnchor",
        description = "Blocks anchors aimed at you: fills the cell over your head and walls off nearby anchors with obsidian",
        category = Category.COMBAT,
    ) {
    private val headBlock =
        bool("Head Block", "Keep the cell over your head filled, so no anchor or crystal can go on top of you", true)
    private val shield =
        bool("Shield", "Put obsidian between you and an anchor near you, where it cuts its blast on you most", true)
    private val minDamage =
        float("Min Damage", "Only shield from an anchor whose blast would deal you at least this much", 4f, 0f, 20f).visibleWhen { shield.value }
    private val minSaving =
        float("Min Saving", "Only place a shield that spares you at least this much", 2f, 0.5f, 20f).visibleWhen { shield.value }
    private val range = float("Range", "How far from you an anchor may be", 5f, 2f, 7f)
    private val airPlace =
        bool("Air Place", "Put a block with nothing beside it straight into the air, on servers that allow it (2b2t)", false)
    private val delay = int("Delay", "Milliseconds between placements", 50, 0, 500)
    private val render = bool("Render", "Show where the block goes", true)
    private val color = color("Color", default = ModColor(120, 200, 255, 150)).visibleWhen { render.value }

    private val timer = Timer()
    private var shown: BlockPos? = null

    override fun onEnable() {
        timer.reset()
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            tick(player, level)
        }
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !render.value) return@onEvent
            val pos = shown ?: return@onEvent
            event.ctx.draw { BoxStyle.draw(this, AABB(pos), color.value.rgb, color.value.a / 255f) }
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        ActionScheduler.cancel(this)
        shown = null
    }

    private fun tick(
        player: LocalPlayer,
        level: ClientLevel,
    ) {
        // Anchors don't explode in the Nether.
        if (level.dimension() == Level.NETHER || player.isDeadOrDying) {
            shown = null
            return
        }
        if (ActionScheduler.hasPending(this) || !timer.passed(delay.value.toLong())) return
        val slot = InventoryManager.findHotbarSlot(Items.OBSIDIAN)
        if (slot == -1) {
            shown = null
            return
        }
        val target = (if (headBlock.value) headTarget(level, player) else null) ?: (if (shield.value) shieldTarget(level, player) else null)
        shown = target?.pos
        target ?: return
        BlockPlacer.submit(
            owner = this,
            target = target,
            mode = PlaceMode.STRICT,
            priority = CombatPriority.SURROUND,
            silentSlot = slot,
            onPlaced = { timer.reset() },
        )
    }

    private fun headTarget(
        level: ClientLevel,
        player: LocalPlayer,
    ): PlacementTarget? {
        val head = BlockPos.containing(player.x, player.y, player.z).above(2)
        if (!BlockPlacer.canOccupy(level, head) || !player.isWithinBlockInteractionRange(head, 0.0)) return null
        return click(level, player, head)
    }

    /** The cell that cuts the worst anchor's blast on you most, if that spares at least Min Saving. */
    private fun shieldTarget(
        level: ClientLevel,
        player: LocalPlayer,
    ): PlacementTarget? {
        val anchor = worstAnchor(level, player) ?: return null
        val center = Vec3.atCenterOf(anchor.first)
        var best: PlacementTarget? = null
        var bestDamage = anchor.second - minSaving.value
        for (dir in Direction.entries) {
            val side = anchor.first.relative(dir)
            for (spot in arrayOf(side, side.above())) {
                if (spot == anchor.first || !BlockPlacer.canOccupy(level, spot) || !player.isWithinBlockInteractionRange(spot, 0.0)) continue
                val damage = DamageManager.anchorDamageWithShield(center, player, spot)
                if (damage > bestDamage) continue
                val target = click(level, player, spot) ?: continue
                // Never against the anchor itself: obsidian clicked onto one would only use it.
                if (target.air == null && level.getBlockState(target.support).`is`(Blocks.RESPAWN_ANCHOR)) continue
                bestDamage = damage
                best = target
            }
        }
        return best
    }

    /** The anchor in range that would hurt you most, at least Min Damage, with that damage; one that hurts an enemy more is skipped as yours. */
    private fun worstAnchor(
        level: ClientLevel,
        player: LocalPlayer,
    ): Pair<BlockPos, Float>? {
        val reach = range.value.toDouble()
        var worst: Pair<BlockPos, Float>? = null
        for (pos in BlockPos.betweenClosed(BlockPos.containing(player.eyePosition.subtract(reach, reach, reach)), BlockPos.containing(player.eyePosition.add(reach, reach, reach)))) {
            if (!level.getBlockState(pos).`is`(Blocks.RESPAWN_ANCHOR)) continue
            val center = Vec3.atCenterOf(pos)
            if (center.distanceToSqr(player.eyePosition) > reach * reach) continue
            val self = DamageManager.calculateAnchorDamage(center, player)
            if (self < minDamage.value || (worst != null && self <= worst.second)) continue
            if (hurtsEnemyMore(level, player, center, self)) continue
            worst = pos.immutable() to self
        }
        return worst
    }

    private fun hurtsEnemyMore(
        level: ClientLevel,
        player: LocalPlayer,
        center: Vec3,
        self: Float,
    ): Boolean = level.players().any { other ->
        other !== player && other.isAlive && !FriendManager.isFriend(other.uuid) && other.distanceToSqr(center) <= ENEMY_RANGE_SQ &&
            DamageManager.calculateAnchorDamage(center, other) > self
    }

    private fun click(
        level: ClientLevel,
        player: LocalPlayer,
        pos: BlockPos,
    ): PlacementTarget? {
        BlockPlacer.resolve(level, player, pos)?.let { return it }
        if (airPlace.value) BlockPlacer.resolveAir(level, player, pos, BlockPlacer.defaultAirClick())?.let { return it }
        return null
    }

    private companion object {
        /** An anchor's blast reaches about this far. */
        const val ENEMY_RANGE_SQ = 12.0 * 12.0
    }
}
