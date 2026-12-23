package dev.delicate.util.entity

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.world.entity.Entity

object FakePlayerRegistry : Resettable {
    private val ids = HashSet<Int>()

    /** Entities get no id in the constructor, so fake players take negative ones from here. */
    private var nextId = -1

    fun assignId(entity: Entity) {
        entity.setId(nextId--)
    }

    fun register(entity: Entity) {
        ids.add(entity.id)
    }

    fun unregister(entity: Entity) {
        ids.remove(entity.id)
        cooldowns.remove(entity.id)
    }

    /** Server ticks left on each dummy's damage cooldown, published by the dummy itself: its stand-in for the server. */
    private val cooldowns = HashMap<Int, Int>()

    fun setCooldown(
        entity: Entity,
        ticks: Int,
    ) {
        cooldowns[entity.id] = ticks
    }

    fun cooldown(entity: Entity): Int = cooldowns[entity.id] ?: 0

    fun isFake(entity: Entity): Boolean = ids.isNotEmpty() && ids.contains(entity.id)

    val isEmpty: Boolean get() = ids.isEmpty()

    override fun onReset(reason: ResetReason) {
        ids.clear()
        cooldowns.clear()
    }
}
