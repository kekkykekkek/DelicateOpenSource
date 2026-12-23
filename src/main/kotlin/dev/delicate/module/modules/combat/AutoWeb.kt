package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.entity.MotionPrediction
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
import net.minecraft.world.level.block.Blocks

/** Drops a cobweb on a target's feet. */
class AutoWeb :
    Module(
        name = "AutoWeb",
        description = "Places cobwebs on a target's feet and head",
        category = Category.COMBAT,
    ) {
    private val range = float("Range", "How far a target may be", 4.5f, 2f, 6f)
    private val feet = bool("Feet", "Web the block they stand in", true)
    private val head = bool("Head", "Web the block at their head too", false)
    private val skipWebbed = bool("Skip Webbed", "Leave a target already standing in a web", true)
    private val predict = bool("Predict", "Web where the target is about to be, and under them while they are in the air", true)
    private val predictTicks = int("Predict Ticks", "How many ticks ahead", 4, 1, 8).visibleWhen { predict.value }
    private val mode = enum("Mode", listOf("Strict", "Packet"), 0, "Strict waits for the turn, Packet does not")
    private val delay = int("Delay", "Milliseconds between webs", 100, 0, 1000)
    private val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 175f, 20f, 180f)
    private val mobs = bool("Mobs", "Also web hostile mobs", false)

    private val autoDisable = disableTriggers()

    private val timer = Timer()
    private val missing = ArrayList<BlockPos>(3)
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
            tick(player, world)
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
        missing.clear()
    }

    private fun tick(
        player: LocalPlayer,
        world: Level,
    ) {
        val target =
            TargetManager.query(
                TargetManager.Filter(range = range.value + REACH_SLACK, players = true, hostile = mobs.value, fakePlayers = true),
            ) ?: return release()

        collect(world, player, target)
        if (missing.isEmpty()) return release()

        val slot = InventoryManager.findHotbarSlot(Items.COBWEB)
        if (slot < 0) return release()
        if (!timer.passed(delay.value.toLong())) return

        for (pos in missing) {
            // No support blocks: the held item is a web, and a web is no floor for another.
            val placement = BlockPlacer.resolve(world, player, pos, passable = true) ?: continue
            if (mode.value == 1) {
                InventoryManager.swap(slot) {
                    BlockPlacer.submit(owner = this, target = placement, hand = InteractionHand.MAIN_HAND, mode = PlaceMode.PACKET, priority = ROTATION_PRIORITY)
                    BlockPlacer.restoreLook()
                }
                timer.reset()
                return
            }
            if (ActionScheduler.hasPending(this)) return
            BlockPlacer.submit(
                owner = this,
                target = placement,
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

    private fun collect(
        world: Level,
        player: LocalPlayer,
        target: LivingEntity,
    ) {
        missing.clear()
        val now = target.blockPosition()
        if (skipWebbed.value && (world.getBlockState(now).`is`(Blocks.COBWEB) || world.getBlockState(now.above()).`is`(Blocks.COBWEB))) return
        val at =
            if (predict.value) {
                EntityTracker.predictInto(target, predictTicks.value, prediction)
                BlockPos.containing(prediction.x, prediction.y, prediction.z)
            } else {
                now
            }
        if (feet.value) {
            add(world, player, at)
            // In the air, the cell under them is where they land.
            if (predict.value && !target.onGround()) add(world, player, at.below())
        }
        if (head.value) add(world, player, at.above())
    }

    private fun add(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        if (!world.getBlockState(pos).canBeReplaced()) return
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return
        missing.add(pos)
    }

    private companion object {
        const val ROTATION_PRIORITY = CombatPriority.WEB
        const val REACH_SLACK = 1.5f
    }
}
