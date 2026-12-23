package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PistonAim
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.piston.PistonBaseBlock
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.AABB

/** Locks a holed enemy down with a piston at head height. */
class Pusher :
    Module(
        name = "Pusher",
        description = "Fires a piston into a holed enemy's head space: shoves them out where there is room, else forces them to crawl",
        category = Category.COMBAT,
    ) {
    private val page = pages(PAGE_TARGET, PAGE_PLACE, PAGE_RENDER)

    private val range = float("Range", "How far a target may be", 5f, 2f, 7f).on(page, PAGE_TARGET)
    private val onlyHoled = bool("Only Holed", "Only go for a target standing in a hole", true).on(page, PAGE_TARGET)
    private val ignoreNaked = bool("Ignore Nakeds", "Skip players wearing no armour", true).on(page, PAGE_TARGET)
    private val fakePlayers = bool("Fake Players", "Also go for practice dummies", false).on(page, PAGE_TARGET)
    private val mode =
        enum(
            "Mode",
            listOf(MODE_LOCK, MODE_PUSH),
            0,
            "Lock: any side whose piston fills their head space, shoving them out where it can and forcing a crawl where " +
                "it cannot. Push Out: only a side with room to shove them a block out",
        ).on(page, PAGE_TARGET)
    private val autoDisable =
        bool("Auto Disable", "Switch off once the target's head space is blocked", true).on(page, PAGE_TARGET)

    private val order =
        enum(
            "Order",
            listOf(ORDER_POWER, ORDER_PISTON),
            0,
            "Power First: the redstone block goes down first, so the piston fires the tick it lands. Piston First: the " +
                "piston goes down first and is powered after",
        ).on(page, PAGE_PLACE)
    private val delay = int("Delay", "Milliseconds between placements", 50, 0, 500).on(page, PAGE_PLACE)
    private val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 180f, 20f, 180f).on(page, PAGE_PLACE)
    private val raytrace =
        bool("Raytrace", "Only click points the eye sees with nothing in the way, for servers that check it", false)
            .on(page, PAGE_PLACE)

    private val render = bool("Render", "Draw where the piston and its power go", true).on(page, PAGE_RENDER)
    private val renderColor =
        color("Render Color", default = ModColor(255, 170, 60, 160)).on(page, PAGE_RENDER) { render.value }

    private val timer = Timer()
    private var target: LivingEntity? = null

    /** The side being worked: kept while its piston stands, so a half-built push is finished, not restarted. */
    private var side: Direction? = null
    private val cells = ArrayList<BlockPos>(2)

    override val info: String? get() = target?.name?.string

    override fun onEnable() {
        timer.reset()

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            tick(player, level)
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !render.value || cells.isEmpty()) return@onEvent
            val rgb = renderColor.value.rgb
            val alpha = renderColor.value.a / 255f
            event.ctx.draw { for (pos in cells) BoxStyle.draw(this, AABB(pos), rgb, alpha) }
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        CombatCoordinator.release(this)
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
        target = null
        side = null
        cells.clear()
    }

    private fun tick(
        player: LocalPlayer,
        level: Level,
    ) {
        val found =
            TargetManager.queryShared(
                TargetManager.Filter(range = range.value, fakePlayers = fakePlayers.value, ignoreNaked = ignoreNaked.value),
                target,
            )
        if (found == null || !found.onGround()) {
            release()
            return
        }
        if (found !== target) side = null
        target = found

        val feet = found.blockPosition()
        val head = feet.above()

        // Already done: the head space holds a piston head, or they are down to a crawl.
        if (locked(level, found, head)) {
            RotationManager.withdraw(this)
            cells.clear()
            if (autoDisable.value) disable()
            return
        }

        if (onlyHoled.value && !Holes.isHole(level, feet)) {
            release()
            return
        }
        if (!level.getBlockState(head).isAir) {
            release()
            return
        }

        val pistonSlot = InventoryManager.findHotbarSlot(Items.PISTON, Items.STICKY_PISTON)
        val powerSlot = InventoryManager.findHotbarSlot(Items.REDSTONE_BLOCK)
        if (pistonSlot < 0 || powerSlot < 0) {
            release()
            return
        }

        val plan = plan(level, player, feet, head)
        if (plan == null) {
            release()
            target = found
            return
        }
        side = plan.side

        cells.clear()
        cells.add(plan.piston)
        plan.power?.let { cells.add(it.pos) }
        CombatCoordinator.reserve(this, cells)

        if (ActionScheduler.hasPending(this) || !timer.passed(delay.value.toLong())) return

        val pistonState = level.getBlockState(plan.piston)
        val standing = pistonState.block is PistonBaseBlock
        val powered = powered(level, plan.piston, head)

        when {
            // Ours, unpowered: power it.
            standing && !powered -> placePower(plan, powerSlot)

            // Powered and still not out: something is in the way or the update is on its way. Wait.
            standing -> return

            order.value == 0 && !powered -> placePower(plan, powerSlot)

            else -> placePiston(player, plan, pistonSlot)
        }
    }

    /** True once [head] is filled by a piston head or the target can no longer stand. */
    private fun locked(
        level: Level,
        target: LivingEntity,
        head: BlockPos,
    ): Boolean {
        val state = level.getBlockState(head)
        if (state.`is`(Blocks.PISTON_HEAD) || state.`is`(Blocks.MOVING_PISTON)) return true
        return target.bbHeight < STANDING_HEIGHT && !target.isInWater
    }

    private class Plan(
        val side: Direction,
        val piston: BlockPos,
        /** Null while a piston already stands at [piston]. */
        val aim: PistonAim.Aim?,
        val power: PlacementTarget?,
    )

    /** The side to push from: the one already started, else one that shoves them out, else the nearest. */
    private fun plan(
        level: Level,
        player: LocalPlayer,
        feet: BlockPos,
        head: BlockPos,
    ): Plan? {
        side?.let { current -> sidePlan(level, player, feet, head, current)?.let { return it } }

        var best: Plan? = null
        var bestScore = Double.MAX_VALUE
        for (direction in Direction.Plane.HORIZONTAL) {
            val plan = sidePlan(level, player, feet, head, direction) ?: continue
            val pushes = roomBeyond(level, feet, head, direction)
            val score = plan.piston.distToCenterSqr(player.x, player.eyeY, player.z) + if (pushes) 0.0 else NO_PUSH_PENALTY
            if (score < bestScore) {
                bestScore = score
                best = plan
            }
        }
        return best
    }

    private fun sidePlan(
        level: Level,
        player: LocalPlayer,
        feet: BlockPos,
        head: BlockPos,
        direction: Direction,
    ): Plan? {
        if (mode.value == 1 && !roomBeyond(level, feet, head, direction)) return null

        val piston = head.relative(direction)
        val state = level.getBlockState(piston)
        val standing = state.block is PistonBaseBlock
        if (standing && state.getValue(BlockStateProperties.FACING) != direction.opposite) return null

        val aim =
            if (standing) {
                null
            } else {
                if (!BlockPlacer.canOccupy(level, piston)) return null
                PistonAim.find(level, player, piston, direction, raytrace.value) ?: return null
            }

        val isPowered = powered(level, piston, head)
        val power = if (isPowered) null else powerTarget(level, player, piston, head)
        // Power first and nowhere for it: not worth starting. A piston going first may become the power's support.
        if (!standing && !isPowered && power == null && order.value == 0) return null
        return Plan(direction, piston, aim, power)
    }

    /** Whether the cells beyond the target, away from a piston on [direction], are open at both heights. */
    private fun roomBeyond(
        level: Level,
        feet: BlockPos,
        head: BlockPos,
        direction: Direction,
    ): Boolean = !Holes.isSolid(level, head.relative(direction.opposite)) && !Holes.isSolid(level, feet.relative(direction.opposite))

    private fun powered(
        level: Level,
        piston: BlockPos,
        head: BlockPos,
    ): Boolean {
        for (direction in Direction.entries) {
            val next = piston.relative(direction)
            if (next != head && level.getBlockState(next).`is`(Blocks.REDSTONE_BLOCK)) return true
        }
        return false
    }

    /** Where a redstone block powering [piston] can go: any side but its front, against the piston itself once it stands. */
    private fun powerTarget(
        level: Level,
        player: LocalPlayer,
        piston: BlockPos,
        head: BlockPos,
    ): PlacementTarget? {
        var best: PlacementTarget? = null
        var bestDistance = Double.MAX_VALUE
        for (direction in POWER_SIDES) {
            val pos = piston.relative(direction)
            if (pos == head) continue
            val placement = BlockPlacer.resolve(level, player, pos) ?: continue
            if (raytrace.value && !PistonAim.clearLine(level, player, placement.hit, placement.support)) continue
            val distance = placement.hit.distanceToSqr(player.x, player.eyeY, player.z)
            if (distance < bestDistance) {
                bestDistance = distance
                best = placement
            }
        }
        return best
    }

    private fun placePiston(
        player: LocalPlayer,
        plan: Plan,
        slot: Int,
    ) {
        val aim = plan.aim ?: return
        RotationManager.submit(this, aim.yaw, aim.pitch, ROTATION_PRIORITY, rotationSpeed.value)

        // The server places by the look it holds, so wait until that look points along the push.
        val held = RotationManager.heldLook() ?: return
        if (PistonAim.lead(held.x, held.y, plan.side) <= 0f || !PistonAim.settled()) return
        if (!Interactions.heldLookMeets(player, AABB(aim.target.support), player.blockInteractionRange())) return

        val placed = InventoryManager.swap(slot) { BlockPlacer.placeNow(this, aim.target, look = false) }
        if (placed) timer.reset()
    }

    private fun placePower(
        plan: Plan,
        slot: Int,
    ) {
        val power = plan.power ?: return
        BlockPlacer.submit(
            owner = this,
            target = power,
            mode = PlaceMode.STRICT,
            priority = ROTATION_PRIORITY,
            speed = rotationSpeed.value,
            silentSlot = slot,
            onPlaced = { timer.reset() },
        )
    }

    private companion object {
        const val PAGE_TARGET = "Target"
        const val PAGE_PLACE = "Place"
        const val PAGE_RENDER = "Render"

        const val MODE_LOCK = "Lock"
        const val MODE_PUSH = "Push Out"
        const val ORDER_POWER = "Power First"
        const val ORDER_PISTON = "Piston First"

        const val ROTATION_PRIORITY = CombatPriority.TRAP

        /** Shorter than this, a player is crawling or swimming. */
        const val STANDING_HEIGHT = 1.0f

        /** Squared blocks a side that cannot shove them out counts as being further away. */
        const val NO_PUSH_PENALTY = 4.0

        /** Redstone block spots around a piston, in order of preference: above it keeps out of everyone's way. */
        val POWER_SIDES =
            arrayOf(Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN)
    }
}
