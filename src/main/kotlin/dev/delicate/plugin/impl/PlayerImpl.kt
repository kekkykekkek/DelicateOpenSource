package dev.delicate.plugin.impl

import dev.delicate.DelicateMod
import dev.delicate.plugin.PluginContextImpl
import dev.delicate.plugin.api.PluginPlayer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import net.minecraft.world.InteractionHand

class PlayerImpl(
    private val ctx: PluginContextImpl,
) : PluginPlayer {
    // - Owner object for the host's claim tables
    private val owner = Any()
    private var lastAttackTick = -1L
    private var lastUseTick = -1L

    init {
        ctx.handle.onClose {
            RotationManager.withdraw(owner)
            InventoryManager.releaseSlot(owner)
        }
    }

    override fun rotate(
        yaw: Float,
        pitch: Float,
        priority: Int,
    ) {
        require(yaw.isFinite() && pitch.isFinite()) { "rotation must be finite" }
        RotationManager.submit(owner, yaw, pitch.coerceIn(-90f, 90f), priority.coerceIn(0, MAX_PRIORITY))
    }

    override fun selectSlot(slot: Int) {
        require(slot in 0..8) { "slot must be 0-8" }
        InventoryManager.requestSlot(owner, slot, 0)
    }

    override fun releaseSlot() = InventoryManager.releaseSlot(owner)

    override fun attack(entityId: Int): Boolean {
        val player = DelicateMod.mc.player ?: return false
        val target = DelicateMod.mc.level?.getEntity(entityId) ?: return false
        if (target === player || !target.isAlive) return false
        if (player.distanceTo(target) > player.entityInteractionRange() + 1.0) return false
        // - One action of each kind a tick
        if (PluginRuntime.ticks == lastAttackTick) return false
        lastAttackTick = PluginRuntime.ticks
        return Interactions.attack(player, target)
    }

    override fun useItem(offhand: Boolean): Boolean {
        val player = DelicateMod.mc.player ?: return false
        val gameMode = DelicateMod.mc.gameMode ?: return false
        if (PluginRuntime.ticks == lastUseTick) return false
        lastUseTick = PluginRuntime.ticks
        gameMode.useItem(player, if (offhand) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND)
        return true
    }

    private companion object {
        /** - Below every built-in claim (CombatPriority.AURA is 10) */
        const val MAX_PRIORITY = 9
    }
}
