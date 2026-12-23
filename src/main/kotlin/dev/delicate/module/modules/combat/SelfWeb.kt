package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks

/** Puts a cobweb in the block you stand in. */
class SelfWeb :
    Module(
        name = "SelfWeb",
        description = "Webs your own feet, when an enemy comes close or always",
        category = Category.COMBAT,
    ) {
    private val smart = bool("Smart", "Only web while an enemy is within Enemy Range", true)
    private val enemyRange = float("Enemy Range", "How close an enemy has to be", 4f, 1f, 8f).visibleWhen { smart.value }
    private val onlyHoled = bool("Only Holed", "Only web while you stand in a hole", true)
    private val head = bool("Head", "Also web the block at your head", false)
    private val mode = enum("Mode", listOf("Strict", "Packet"), 0, "Strict waits for the turn, Packet does not")
    private val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 175f, 20f, 180f)
    private val delay = int("Delay", "Milliseconds between webs", 150, 0, 1000)
    private val disableAfter = bool("Disable After", "Switch off once your feet are webbed", false)

    private val autoDisable = disableTriggers()

    private val timer = Timer()
    private val missing = ArrayList<BlockPos>(2)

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
        val feet = player.blockPosition()
        if (disableAfter.value && world.getBlockState(feet).`is`(Blocks.COBWEB)) {
            disable()
            return
        }
        if (onlyHoled.value && !Holes.isHole(world, feet)) return release()
        if (smart.value && !enemyNear()) return release()

        missing.clear()
        if (world.getBlockState(feet).canBeReplaced()) missing.add(feet)
        if (head.value && world.getBlockState(feet.above()).canBeReplaced()) missing.add(feet.above())
        if (missing.isEmpty()) return release()

        val slot = InventoryManager.findHotbarSlot(Items.COBWEB)
        if (slot < 0 || !timer.passed(delay.value.toLong())) return

        for (pos in missing) {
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

    private fun enemyNear(): Boolean = TargetManager.query(TargetManager.Filter(range = enemyRange.value, players = true, fakePlayers = true)) != null

    private companion object {
        const val ROTATION_PRIORITY = CombatPriority.WEB
    }
}
