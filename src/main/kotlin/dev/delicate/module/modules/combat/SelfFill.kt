package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import kotlin.math.abs

/** Seals the holes next to yours. */
class SelfFill :
    Module(
        name = "SelfFill",
        description = "Fills the holes around you so nobody can use them against you",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val radius = int("Radius", "Blocks around you to search", 3, 1, 6)
    val vertical = int("Vertical", "Levels above and below you to search", 1, 0, 3)

    val mode = enum("Mode", listOf("Strict", "Packet"), 0, "Strict waits for the turn, Packet does not")
    val delay = int("Delay", "Milliseconds between placements", 100, 0, 1000)
    val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 170f, 20f, 180f)

    val onlyObsidian = bool("Obsidian Only", "Refuse to fill with anything softer", true)
    val keepMine = bool("Keep Mine", "Never fill the hole you are standing in", true)
    val onlyOnGround = bool("Only On Ground", "Do nothing while airborne", true)

    val requireTarget = bool("Require Target", "Only fill while somebody is nearby", true)
    val targetRange =
        float("Target Range", "How close somebody has to be to count", 8f, 2f, 16f)
            .visibleWhen { requireTarget.value }
    val fakePlayers = bool("Fake Players", "Also react to practice targets", false)

    private val autoDisable = disableTriggers()

    private val timer = Timer()
    private val candidates = ArrayList<BlockPos>(16)
    private val targets = ArrayList<LivingEntity>(8)

    override fun onEnable() {
        timer.reset()
        autoDisable.arm()

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent
            if (autoDisable.check(player) != null) {
                disable()
                return@onEvent
            }

            if (onlyOnGround.value && !player.onGround()) {
                release()
                return@onEvent
            }

            if (requireTarget.value) {
                TargetManager.queryAll(
                    TargetManager.Filter(range = targetRange.value, fakePlayers = fakePlayers.value),
                    targets,
                )
                if (targets.isEmpty()) {
                    release()
                    return@onEvent
                }
            }

            val slot = fillSlot()
            if (slot < 0) {
                release()
                return@onEvent
            }

            collectHoles(world, player)
            if (candidates.isEmpty()) {
                release()
                return@onEvent
            }

            if (!timer.passed(delay.value.toLong())) return@onEvent

            place(world, player, slot)
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        CombatCoordinator.release(this)
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
        candidates.clear()
        targets.clear()
    }

    private fun fillSlot(): Int = if (onlyObsidian.value) {
        InventoryManager.findHotbarSlot(Items.OBSIDIAN)
    } else {
        InventoryManager.findHotbarSlot(Items.OBSIDIAN, Items.CRYING_OBSIDIAN, Items.NETHERITE_BLOCK)
    }

    private fun collectHoles(
        world: Level,
        player: LocalPlayer,
    ) {
        candidates.clear()

        val origin = player.blockPosition()
        val limit = radius.value
        val limitY = vertical.value

        for (dx in -limit..limit) {
            for (dy in -limitY..limitY) {
                for (dz in -limit..limit) {
                    if (keepMine.value && dx == 0 && dy == 0 && dz == 0) continue
                    if (dx * dx + dz * dz > limit * limit) continue

                    val pos = BlockPos(origin.x + dx, origin.y + dy, origin.z + dz)

                    if (!Holes.isHole(world, pos)) continue
                    if (!BlockPlacer.canOccupy(world, pos)) continue
                    if (!player.isWithinBlockInteractionRange(pos, 0.0)) continue

                    candidates.add(pos)
                }
            }
        }

        // Nearest first: the hole beside you is the one that is about to be used.
        candidates.sortBy { abs(it.x - origin.x) + abs(it.y - origin.y) + abs(it.z - origin.z) }
    }

    private fun place(
        world: Level,
        player: LocalPlayer,
        slot: Int,
    ) {
        // Our blocks keep crystals out of them, and a block that keeps us alive takes the tick.
        CombatCoordinator.reserve(this, candidates)
        // Only a block we can actually put down claims the tick; an unplaceable one would starve the aura.
        if (candidates.any { player.isWithinBlockInteractionRange(it, 0.0) && BlockPlacer.resolveOrSupport(world, player, it) != null }) {
            CombatCoordinator.defend(this)
        }
        for (pos in candidates) {
            val target = BlockPlacer.resolveOrSupport(world, player, pos) ?: continue

            if (mode.value == 1) {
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
            return
        }
    }

    private companion object {
        const val ROTATION_PRIORITY = CombatPriority.SELF_FILL
    }
}
