package dev.delicate.module.modules.combat

import dev.delicate.event.EventBus
import dev.delicate.event.events.AttackEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.player.InventoryManager
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal

/**
 * Removes an end crystal client-side the moment you hit it, so the next can go down without waiting a round trip. For
 * crystalling by hand: it stands aside for AutoCrystal, which may need to hit a crystal again.
 */
class CrystalOptimizer :
    Module(
        name = "CrystalOptimizer",
        description = "Removes a crystal the instant you hit it, so the next one goes straight down. For hand crystalling",
        category = Category.GHOST,
    ) {
    private val weaknessCheck =
        bool(
            "Weakness Check",
            "Leave a crystal alone when Weakness means your hit can't break it, so it never vanishes here yet stays there",
            true,
        )

    override fun onEnable() {
        // Last of all, so an attack something else cancels is never taken for one that landed.
        onEvent<AttackEvent>(EventBus.Priority.LOWEST) { event ->
            if (event.cancelled) return@onEvent
            val crystal = event.target as? EndCrystal ?: return@onEvent
            val player = mc.player ?: return@onEvent
            if (event.player !== player || !crystal.isAlive) return@onEvent
            if (ModuleManager.get<AutoCrystal>()?.enabled == true) return@onEvent
            // The server judges the hit by what it holds, which a silent swap can leave different from the hand on screen.
            val held = InventoryManager.sentSlot().takeIf { it in 0..8 }?.let { player.inventory.getItem(it) } ?: player.mainHandItem
            if (weaknessCheck.value && DamageManager.attackDamage(player, held) <= 0.0) return@onEvent

            // The attack packet is built from this object's id, which outlives its removal from the level.
            mc.level?.removeEntity(crystal.id, Entity.RemovalReason.KILLED)
        }
    }
}
