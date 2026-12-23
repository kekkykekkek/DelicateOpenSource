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
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** Lines an enemy's hole with a ladder or vine, so a pearl thrown to phase into the wall hits that instead. */
class AntiPhase :
    Module(
        name = "AntiPhase",
        description = "Puts a ladder or vine against the wall of an enemy's hole, so they cannot pearl-phase into it",
        category = Category.COMBAT,
    ) {
    private val material = enum("Material", listOf(MATERIAL_LADDER, MATERIAL_VINE), 0, "What to line the hole with")
    private val range = float("Range", "How far the enemy may be", 5f, 2f, 7f)
    private val delay = int("Delay", "Milliseconds between placements", 150, 0, 1000)
    private val ignoreCrawling = bool("Ignore Crawling", "Leave enemies crawling in their hole alone: a crawler cannot phase", true)
    private val render = bool("Render", "Show where the lining goes", true)
    private val color = color("Color", default = ModColor(255, 170, 60, 160)).visibleWhen { render.value }

    private val timer = Timer()
    private var shown: AABB? = null

    override fun onEnable() {
        timer.reset()
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            tick(player, level)
        }
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !render.value) return@onEvent
            val box = shown ?: return@onEvent
            event.ctx.draw { BoxStyle.draw(this, box, color.value.rgb, color.value.a / 255f) }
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
        if (ActionScheduler.hasPending(this) || !timer.passed(delay.value.toLong())) return
        val item = if (material.current == MATERIAL_VINE) Items.VINE else Items.LADDER
        val slot = InventoryManager.findHotbarSlot(item)
        if (slot == -1) {
            shown = null
            return
        }
        val rangeSq = range.value.toDouble() * range.value
        for (enemy in level.players()) {
            if (enemy === player || !enemy.isAlive || FriendManager.isFriend(enemy.uuid)) continue
            if (enemy.distanceToSqr(player) > rangeSq) continue
            val lining = lining(player, level, enemy, item) ?: continue
            shown = AABB(lining.pos)
            val (yaw, pitch) = RotationUtil.rotationsTo(player.getEyePosition(), lining.hit)
            BlockPlacer.submit(
                owner = this,
                target = lining,
                mode = PlaceMode.STRICT,
                priority = CombatPriority.TRAP,
                silentSlot = slot,
                yaw = yaw,
                pitch = pitch,
                onPlaced = { timer.reset() },
            )
            return
        }
        shown = null
    }

    /** The wall of [enemy]'s hole to line: its inner face is in reach and seen, and looking at it attaches the lining there. */
    private fun lining(
        player: LocalPlayer,
        level: ClientLevel,
        enemy: Player,
        item: Item,
    ): PlacementTarget? {
        if (!enemy.onGround() || enemy.isSwimming) return null
        if (ignoreCrawling.value && enemy.bbHeight < STANDING_HEIGHT) return null
        val cell = enemy.blockPosition()
        if (!Holes.isHole(level, cell)) return null
        if (level.getBlockState(cell).`is`(BlockTags.CLIMBABLE)) return null

        val eye = player.getEyePosition()
        var best: PlacementTarget? = null
        var bestDistance = Double.MAX_VALUE
        for (toward in Direction.Plane.HORIZONTAL) {
            val wall = cell.relative(toward)
            val face = toward.opposite
            // The lining hugs this wall; it must not cut into the enemy, or the server refuses it.
            if (liningBox(cell, toward).intersects(enemy.boundingBox)) continue
            if (!player.isWithinBlockInteractionRange(wall, 0.0)) continue
            if (AntiCheatConfig.strictDirection && !BlockPlacer.isFaceVisible(level, player, wall, face)) continue
            val hit = Vec3.atCenterOf(wall).add(face.unitVec3.scale(HALF))
            if (hit.distanceTo(eye) > player.blockInteractionRange() - HIT_MARGIN) continue
            // Ladders and vines attach to the wall in the look's main horizontal direction.
            val dx = hit.x - eye.x
            val dz = hit.z - eye.z
            val main = if (abs(dx) >= abs(dz)) (if (dx > 0) Direction.EAST else Direction.WEST) else (if (dz > 0) Direction.SOUTH else Direction.NORTH)
            if (main != toward) continue
            if (item == Items.VINE && !level.getBlockState(wall).isFaceSturdy(level, wall, face)) continue
            val distance = hit.distanceToSqr(eye)
            if (distance < bestDistance) {
                bestDistance = distance
                best = PlacementTarget(cell, wall, face, hit, passable = true)
            }
        }
        return best
    }

    /** A ladder's slab against the wall in direction [toward], 3/16 thick. */
    private fun liningBox(
        cell: BlockPos,
        toward: Direction,
    ): AABB {
        val x = cell.x.toDouble()
        val y = cell.y.toDouble()
        val z = cell.z.toDouble()
        return when (toward) {
            Direction.EAST -> AABB(x + 1 - THICKNESS, y, z, x + 1, y + 1, z + 1)
            Direction.WEST -> AABB(x, y, z, x + THICKNESS, y + 1, z + 1)
            Direction.SOUTH -> AABB(x, y, z + 1 - THICKNESS, x + 1, y + 1, z + 1)
            else -> AABB(x, y, z, x + 1, y + 1, z + THICKNESS)
        }
    }

    private companion object {
        const val MATERIAL_LADDER = "Ladder"
        const val MATERIAL_VINE = "Vine"

        const val THICKNESS = 3.0 / 16.0
        const val HALF = 0.5
        const val HIT_MARGIN = 0.05

        /** Below this a player is crawling or swimming. */
        const val STANDING_HEIGHT = 1.0f
    }
}
