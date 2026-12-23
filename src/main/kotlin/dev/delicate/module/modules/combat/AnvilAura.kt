package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.ColorSource
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.item.FallingBlockEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB

/** Drops anvils on a target's head. */
class AnvilAura :
    Module(
        name = "AnvilAura",
        description = "Drops anvils on a target's head, building a pillar to hang them from when nothing is beside it",
        category = Category.COMBAT,
    ) {
    private val page = pages(PAGE_TARGET, PAGE_PLACE, PAGE_RENDER)

    private val range = float("Range", "How far a target may be", 4.5f, 2f, 6f).on(page, PAGE_TARGET)
    private val height =
        int("Height", "Blocks of air between their head and the anvil; a longer fall hits harder", 1, 0, 3).on(page, PAGE_TARGET)
    private val onlyHoled =
        bool("Only Holed", "Only drop on a target standing in a hole, who cannot step out from under it", true).on(page, PAGE_TARGET)
    private val ignoreNaked = bool("Ignore Nakeds", "Leave players wearing no armour alone", false).on(page, PAGE_TARGET)
    private val fakePlayers = bool("Fake Players", "Drop on practice dummies too", true).on(page, PAGE_TARGET)

    private val pillar =
        bool("Pillar", "With nothing to place the anvil against, build obsidian up beside the target first", true)
            .on(page, PAGE_PLACE)
    private val mode = enum("Mode", MODES, 0, "Strict waits for the turn, Packet does not").on(page, PAGE_PLACE)
    private val delay = int("Delay", "Milliseconds between placements", 100, 0, 1000).on(page, PAGE_PLACE)
    private val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 175f, 20f, 180f).on(page, PAGE_PLACE)

    private val render = bool("Render", "Draw where the anvil and the pillar go", true).on(page, PAGE_RENDER)
    private val renderColor =
        color("Render Color", default = ModColor(255, 90, 90, 140), sync = ColorSource.TARGET).on(page, PAGE_RENDER) { render.value }

    private val timer = Timer()

    /** What is drawn: the anvil's spot and whatever the pillar still needs. */
    private val planned = ArrayList<BlockPos>(6)

    override fun onEnable() {
        timer.reset()

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent
            tick(player, world)
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !render.value || planned.isEmpty()) return@onEvent
            val rgb = renderColor.value.rgb
            val alpha = renderColor.value.a / 255f
            event.ctx.draw { for (pos in planned) BoxStyle.draw(this, AABB(pos), rgb, alpha) }
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        CombatCoordinator.release(this)
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
        planned.clear()
    }

    private fun tick(
        player: LocalPlayer,
        world: Level,
    ) {
        val target =
            TargetManager.queryShared(
                TargetManager.Filter(
                    range = range.value + REACH_SLACK,
                    players = true,
                    fakePlayers = fakePlayers.value,
                    ignoreNaked = ignoreNaked.value,
                ),
            ) ?: return release()

        CombatManager.update(target)
        val feet = target.blockPosition()
        if (onlyHoled.value && !Holes.isHole(world, feet)) return release()

        val anvil = feet.above(2 + height.value)
        // The anvil has to fall all the way down onto them.
        for (y in 1 until 2 + height.value) {
            if (!world.getBlockState(feet.above(y)).canBeReplaced()) return release()
        }
        if (!BlockPlacer.canOccupy(world, anvil) || CombatCoordinator.isCrystalSpace(anvil)) return release()
        if (!player.isWithinBlockInteractionRange(anvil, 0.0)) return release()

        // One already on its way down: wait for it to land.
        val column = AABB(feet).expandTowards(0.0, 3.0 + height.value, 0.0)
        if (world.getEntitiesOfClass(FallingBlockEntity::class.java, column).isNotEmpty()) return

        val anvilSlot = InventoryManager.findHotbarSlot(Items.ANVIL, Items.CHIPPED_ANVIL, Items.DAMAGED_ANVIL)
        if (anvilSlot < 0) return release()

        planned.clear()
        planned.add(anvil)

        val direct = BlockPlacer.resolve(world, player, anvil)
        if (direct != null) {
            if (timer.passed(delay.value.toLong())) place(direct, anvilSlot)
            return
        }
        if (!pillar.value) return

        val obsidian =
            InventoryManager.findHotbarSlot(Items.OBSIDIAN).takeIf { it >= 0 }
                ?: InventoryManager.findHotbarSlot(Items.ENDER_CHEST)
        if (obsidian < 0) return

        val missing = pillarFor(world, player, feet, anvil) ?: return
        planned.addAll(missing)
        CombatCoordinator.reserve(this, missing)
        if (!timer.passed(delay.value.toLong())) return

        // Bottom up, so every block has the one under it to go against.
        for (pos in missing) {
            val next = BlockPlacer.resolveOrSupport(world, player, pos) ?: continue
            place(next, obsidian)
            return
        }
    }

    /**
     * The blocks missing from the cheapest pillar beside the target up to the anvil's height: the side with the most
     * already standing, then the nearest. Null when none can be built.
     */
    private fun pillarFor(
        world: Level,
        player: LocalPlayer,
        feet: BlockPos,
        anvil: BlockPos,
    ): List<BlockPos>? {
        var best: List<BlockPos>? = null
        var bestDistance = Double.MAX_VALUE

        for (side in Direction.Plane.HORIZONTAL) {
            val missing = ArrayList<BlockPos>(4)
            var buildable = true
            for (y in 0..anvil.y - feet.y) {
                val pos = feet.relative(side).above(y)
                if (!world.getBlockState(pos).canBeReplaced()) continue
                if (!BlockPlacer.canOccupy(world, pos) || CombatCoordinator.isCrystalSpace(pos) ||
                    !player.isWithinBlockInteractionRange(pos, 0.0)
                ) {
                    buildable = false
                    break
                }
                missing.add(pos)
            }
            if (!buildable || missing.isEmpty()) continue

            val distance = missing.first().distToCenterSqr(player.x, player.y, player.z)
            val current = best
            if (current == null || missing.size < current.size || (missing.size == current.size && distance < bestDistance)) {
                best = missing
                bestDistance = distance
            }
        }
        return best
    }

    private fun place(
        target: PlacementTarget,
        slot: Int,
    ) {
        if (mode.value == MODE_PACKET) {
            InventoryManager.swap(slot) {
                BlockPlacer.submit(
                    owner = this,
                    target = target,
                    hand = InteractionHand.MAIN_HAND,
                    mode = PlaceMode.PACKET,
                    priority = ROTATION_PRIORITY,
                )
                BlockPlacer.restoreLook()
            }
            timer.reset()
            return
        }

        if (ActionScheduler.hasPending(this)) return

        BlockPlacer.submit(
            owner = this,
            target = target,
            hand = InteractionHand.MAIN_HAND,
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

        val MODES = listOf("Strict", "Packet")
        const val MODE_PACKET = 1

        const val ROTATION_PRIORITY = CombatPriority.TRAP

        /** Targets drift; a little slack keeps one between ticks. */
        const val REACH_SLACK = 1.0f
    }
}
