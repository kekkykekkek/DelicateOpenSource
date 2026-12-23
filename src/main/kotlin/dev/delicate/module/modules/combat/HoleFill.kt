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
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.entity.MotionPrediction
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
import kotlin.math.ceil

class HoleFill :
    Module(
        name = "HoleFill",
        description = "Fills holes near your target so they cannot use them",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val range = float("Range", "How far to look for a target", 8f, 1f, 16f)
    val radius = int("Radius", "Blocks around the target a hole still counts", 5, 1, 8)
    val vertical = int("Vertical", "Levels above and below the target to search", 2, 0, 4)

    val mode = enum("Mode", listOf("Strict", "Packet"), 0, "Strict waits for the turn, Packet does not")
    val delay = int("Delay", "Milliseconds between placements", 100, 0, 1000)
    val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 170f, 20f, 180f)

    val onlyObsidian = bool("Obsidian Only", "Refuse to fill with anything softer", true)
    val skipOwnHole = bool("Keep Mine", "Never fill the hole you are standing in", true)
    val fakePlayers = bool("Fake Players", "Also react to practice targets", false)
    private val doubles = bool("Doubles", "Also fill two-block holes, both halves", true)
    private val ignoreNaked = bool("Ignore Nakeds", "Do not fill holes for players wearing no armour", false)
    private val ignoreHoled = bool("Ignore Holed", "Leave a target already sitting in a hole alone", true)
    private val selfSafety = bool("Self Safety", "While you are out of a hole, leave the holes within 2 blocks of you open", false)
    private val predict = bool("Predict", "Judge holes by where the target is about to be", true)
    private val predictTicks = int("Predict Ticks", "How many ticks ahead", 4, 1, 8).visibleWhen { predict.value }

    private val autoDisable = disableTriggers()

    private val timer = Timer()
    private val targets = ArrayList<LivingEntity>(8)
    private val candidates = ArrayList<BlockPos>(32)

    /** Where each target stands, or is about to with Predict: the cells holes are measured from. */
    private val feet = ArrayList<BlockPos>(8)
    private val prediction = MotionPrediction()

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

            TargetManager.queryAll(
                TargetManager.Filter(range = range.value, fakePlayers = fakePlayers.value, ignoreNaked = ignoreNaked.value),
                targets,
            )

            locateTargets(world)
            if (feet.isEmpty()) {
                release()
                return@onEvent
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
        feet.clear()
    }

    private fun locateTargets(world: Level) {
        feet.clear()
        for (target in targets) {
            val at = target.blockPosition()
            if (ignoreHoled.value && (Holes.isHole(world, at) || Holes.doublePartner(world, at) != null)) continue
            if (!predict.value) {
                feet.add(at)
                continue
            }
            EntityTracker.predictInto(target, predictTicks.value, prediction)
            feet.add(BlockPos.containing(prediction.x, prediction.y, prediction.z))
        }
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

        if (feet.isEmpty()) return

        val origin = player.blockPosition()
        val exposed = selfSafety.value && !Holes.isHole(world, origin) && Holes.doublePartner(world, origin) == null
        // Your own double: neither half is filled under Keep Mine.
        val ownPartner = if (skipOwnHole.value && doubles.value) Holes.doublePartner(world, origin) else null

        val reach = ceil(player.blockInteractionRange()).toInt() + 1

        for (dx in -reach..reach) {
            for (dy in -reach..reach) {
                for (dz in -reach..reach) {
                    val x = origin.x + dx
                    val y = origin.y + dy
                    val z = origin.z + dz

                    if (skipOwnHole.value && dx == 0 && dy == 0 && dz == 0) continue

                    if (!nearTarget(x, y, z)) continue

                    val pos = BlockPos(x, y, z)

                    if (pos == ownPartner) continue
                    if (exposed && pos.distToCenterSqr(player.x, player.y, player.z) < SELF_SAFETY_SQ) continue
                    if (!Holes.isHole(world, pos) && !(doubles.value && Holes.doublePartner(world, pos) != null)) continue
                    if (!BlockPlacer.canOccupy(world, pos)) continue
                    if (!player.isWithinBlockInteractionRange(pos, 0.0)) continue
                    if (CombatCoordinator.isCrystalSpace(pos)) continue

                    candidates.add(pos)
                }
            }
        }

        // The holes nearest a target first: those are the ones they reach for.
        candidates.sortBy { nearestTargetSq(it) }
    }

    private fun nearestTargetSq(pos: BlockPos): Double {
        var best = Double.MAX_VALUE
        for (at in feet) {
            val distance = pos.distSqr(at)
            if (distance < best) best = distance
        }
        return best
    }

    private fun nearTarget(
        x: Int,
        y: Int,
        z: Int,
    ): Boolean {
        val limitSq = radius.value * radius.value
        val limitY = vertical.value

        for (base in feet) {
            if (abs(y - base.y) > limitY) continue

            val dx = x - base.x
            val dz = z - base.z

            if (dx * dx + dz * dz <= limitSq) return true
        }

        return false
    }

    private fun place(
        world: Level,
        player: LocalPlayer,
        slot: Int,
    ) {
        // Keep crystals out of the blocks this is about to fill.
        CombatCoordinator.reserve(this, candidates)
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
        const val ROTATION_PRIORITY = CombatPriority.HOLE_FILL
        const val SELF_SAFETY_SQ = 4.0
    }
}
