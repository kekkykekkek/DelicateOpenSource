package dev.delicate.util.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player

/** The player you are fighting. */
object CombatManager : Resettable {
    private const val HOLD_TICKS = 10

    private var currentTarget: Player? = null

    private var combatTicks = 0

    fun tick() {
        if (combatTicks > 0) {
            combatTicks--
        }

        if (combatTicks <= 0) {
            currentTarget = null
        }
    }

    /** Called every tick a module is attacking [target]. Mobs don't count, and null changes nothing. */
    fun update(target: LivingEntity?) {
        if (target !is Player) return
        currentTarget = target
        combatTicks = HOLD_TICKS
    }

    fun inCombat(): Boolean = combatTicks > 0

    fun getTarget(): Player? = currentTarget

    fun isTarget(entity: Entity?): Boolean = entity != null &&
        entity == currentTarget

    override fun onReset(reason: ResetReason) {
        currentTarget = null
        combatTicks = 0
    }
}
