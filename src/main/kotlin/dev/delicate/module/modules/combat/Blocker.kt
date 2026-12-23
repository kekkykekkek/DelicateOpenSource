package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.on
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.DamageManager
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
import net.minecraft.world.phys.Vec3

/** Takes away the places a crystal could hurt you from. */
class Blocker :
    Module(
        name = "Blocker",
        description = "Fills the crystal spots that would damage you, worst first",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_DETECT, PAGE_PLACE, PAGE_TARGETS)

    val radius = int("Radius", "Blocks around you to score", 4, 1, 6).on(page, PAGE_DETECT)
    val vertical = int("Vertical", "Levels above and below you to score", 2, 0, 4).on(page, PAGE_DETECT)

    val threshold =
        float("Threshold", "Only block a spot worth at least this much damage to you", 6f, 0.5f, 20f).on(page, PAGE_DETECT)

    val cev = bool("Cev", "Keep the column above your head occupied", true).on(page, PAGE_DETECT)
    val cevHeight =
        int("Cev Height", "How many blocks above your head to keep filled", 1, 1, 3)
            .on(page, PAGE_DETECT) { cev.value }

    val mode = enum("Mode", listOf("Strict", "Packet"), 0, "Strict waits for the turn, Packet does not").on(page, PAGE_PLACE)
    val delay = int("Delay", "Milliseconds between placements", 100, 0, 1000).on(page, PAGE_PLACE)
    val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 170f, 20f, 180f).on(page, PAGE_PLACE)

    val onlyObsidian = bool("Obsidian Only", "Refuse to block with anything softer", true).on(page, PAGE_PLACE)
    val onlyOnGround = bool("Only On Ground", "Do nothing while airborne", true).on(page, PAGE_PLACE)

    val maxBlocks =
        int("Max Blocks", "Most blocks to place before the threat clears", 8, 1, 64).on(page, PAGE_PLACE)

    val requireTarget = bool("Require Target", "Only block while somebody is nearby", true).on(page, PAGE_TARGETS)
    val targetRange =
        float("Target Range", "How close somebody has to be to count", 8f, 2f, 16f)
            .on(page, PAGE_TARGETS) { requireTarget.value }
    val enemyReach =
        float("Enemy Reach", "How far from a target a crystal spot still counts", 5f, 3f, 8f)
            .on(page, PAGE_TARGETS) { requireTarget.value }
    val fakePlayers = bool("Fake Players", "Also react to practice targets", false).on(page, PAGE_TARGETS)

    private val autoDisable = disableTriggers { page.current == PAGE_PLACE }

    private val timer = Timer()
    private val targets = ArrayList<LivingEntity>(8)
    private val candidates = ArrayList<BlockPos>(24)
    private val scores = HashMap<BlockPos, Float>(24)

    /** Blocks placed since the last tick that had nothing to do. Reset by [release]. */
    private var placed = 0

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

            collect(world, player)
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
        scores.clear()
        targets.clear()
        placed = 0
    }

    private fun fillSlot(): Int = if (onlyObsidian.value) {
        InventoryManager.findHotbarSlot(Items.OBSIDIAN)
    } else {
        InventoryManager.findHotbarSlot(Items.OBSIDIAN, Items.CRYING_OBSIDIAN, Items.NETHERITE_BLOCK)
    }

    private fun collect(
        world: Level,
        player: LocalPlayer,
    ) {
        candidates.clear()
        scores.clear()

        val origin = player.blockPosition()

        if (cev.value) {
            for (level in 1..cevHeight.value) {
                val pos = origin.above(1 + level)
                if (!BlockPlacer.canOccupy(world, pos)) continue
                if (!player.isWithinBlockInteractionRange(pos, 0.0)) continue
                candidates.add(pos)
                scores[pos] = Float.MAX_VALUE
            }
        }

        val limit = radius.value
        val limitY = vertical.value

        for (dx in -limit..limit) {
            for (dy in -limitY..limitY) {
                for (dz in -limit..limit) {
                    if (dx * dx + dz * dz > limit * limit) continue

                    val base = BlockPos(origin.x + dx, origin.y + dy, origin.z + dz)
                    val spot = base.above()

                    // The arithmetic tests first; the block, entity and damage lookups after.
                    if (spot in scores) continue
                    if (!withinEnemyReach(spot)) continue
                    if (!player.isWithinBlockInteractionRange(spot, 0.0)) continue

                    // A crystal needs a base it can sit on and air above it.
                    if (!DamageManager.canPlaceCrystal(world, base)) continue
                    if (!BlockPlacer.canOccupy(world, spot)) continue

                    val damage =
                        DamageManager.calculateCrystalDamage(
                            Vec3(base.x + 0.5, base.y + 1.0, base.z + 0.5),
                            player,
                        )

                    if (damage < threshold.value) continue

                    candidates.add(spot)
                    scores[spot] = damage
                }
            }
        }

        candidates.sortByDescending { scores[it] ?: 0f }
    }

    /** A crystal spot only matters if somebody can reach it to place one. */
    private fun withinEnemyReach(spot: BlockPos): Boolean {
        if (!requireTarget.value || targets.isEmpty()) return true

        val limitSq = (enemyReach.value * enemyReach.value).toDouble()
        for (target in targets) {
            val dx = (spot.x + 0.5) - target.x
            val dy = (spot.y + 0.5) - target.eyeY
            val dz = (spot.z + 0.5) - target.z
            if (dx * dx + dy * dy + dz * dz <= limitSq) return true
        }

        return false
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

            if (placed >= maxBlocks.value) return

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

                placed++
                timer.reset()
                return
            }

            // Strict placements have to be resubmitted every tick until one lands.
            if (ActionScheduler.hasPending(this)) return

            BlockPlacer.submit(
                owner = this,
                target = target,
                hand = InteractionHand.MAIN_HAND,
                mode = PlaceMode.STRICT,
                priority = ROTATION_PRIORITY,
                speed = rotationSpeed.value,
                silentSlot = slot,
                onPlaced = {
                    placed++
                    timer.reset()
                },
            )
            return
        }

        // Nothing left that a block can go on: that is a tick with nothing to do.
        if (ActionScheduler.hasPending(this)) return
        release()
    }

    private companion object {
        const val PAGE_DETECT = "Detect"
        const val PAGE_PLACE = "Place"
        const val PAGE_TARGETS = "Targets"

        const val ROTATION_PRIORITY = CombatPriority.BLOCKER
    }
}
