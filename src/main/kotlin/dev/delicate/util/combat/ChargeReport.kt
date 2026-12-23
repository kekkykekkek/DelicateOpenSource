package dev.delicate.util.combat

import dev.delicate.util.entity.PopTracker
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import java.util.Locale

/**
 * What a landed charge took off its target, for SpearGun's Notify line. The damage event and the target's new health
 * can arrive a tick or so apart, so the line waits up to [WAIT_TICKS], then goes without the number.
 */
class ChargeReport {
    private class Landing(
        val entity: LivingEntity,
        val before: Float,
        val pops: Int,
        val tick: Int,
    )

    private var landing: Landing? = null

    /** The target watched last tick, and what it had left then: the health a charge landing this tick started from. */
    private var watchedId = -1
    private var watchedStanding = 0f

    /** A charge landed on [entity] this tick. */
    fun landed(
        entity: Entity,
        tick: Int,
    ) {
        val living = entity as? LivingEntity ?: return
        val before = if (living.id == watchedId) watchedStanding else Float.NaN
        landing = Landing(living, before, pops(living), tick)
    }

    /**
     * Once a tick, after SpearGun's own: the line for a landing whose outcome is now known, if any. Then remembers
     * [target]'s health for the next one.
     */
    fun tick(
        target: LivingEntity?,
        tick: Int,
    ): String? {
        val line = landing?.let { settle(it, tick) }
        watchedId = target?.id ?: -1
        watchedStanding = target?.let { standing(it) } ?: 0f
        return line
    }

    fun reset() {
        landing = null
        watchedId = -1
    }

    private fun settle(
        landing: Landing,
        tick: Int,
    ): String? {
        val waited = tick - landing.tick
        // A new world or player restarts the tick count; that landing is long gone.
        if (waited < 0 || waited > STALE_TICKS) {
            this.landing = null
            return null
        }
        val entity = landing.entity
        val popped = pops(entity) > landing.pops
        val dead = !entity.isAlive || entity.health <= 0f
        val now = standing(entity)
        val moved = !landing.before.isNaN() && landing.before - now > MOVED
        if (!popped && !dead && !moved && waited < WAIT_TICKS) return null
        this.landing = null
        val taken = if (moved && !popped) landing.before - now else null
        return describe(entity.name.string, taken, if (dead || popped) null else now, popped, dead)
    }

    private fun pops(entity: LivingEntity): Int = if (entity is Player) PopTracker.count(entity.uuid) else 0

    private fun standing(entity: LivingEntity): Float = entity.health + entity.absorptionAmount

    companion object {
        /** Ticks to wait for the target's health to move before printing the line without a number. */
        const val WAIT_TICKS = 3

        /** Past this, a landing is forgotten unprinted: the module was off, or the world changed. */
        private const val STALE_TICKS = 40

        /** Less than this is regeneration or rounding, not the charge. */
        private const val MOVED = 0.01f

        /** The Notify line: who, what it took ([taken], when the server shows health), and what is [left], a pop or a kill. */
        fun describe(
            name: String,
            taken: Float?,
            left: Float?,
            popped: Boolean,
            killed: Boolean,
        ): String {
            val line = StringBuilder("charge landed on §f").append(name).append("§r")
            if (taken != null) line.append(" for §c").append(points(taken)).append("§r")
            when {
                killed -> line.append(", §ckilled§r")
                popped -> line.append(", §cpopped a totem§r")
                left != null && taken != null -> line.append(", §f").append(points(left)).append("§r left")
            }
            return line.toString()
        }

        /** Health points to a tenth, without a trailing ".0". */
        private fun points(value: Float): String = String.format(Locale.ROOT, "%.1f", value).removeSuffix(".0")
    }
}
