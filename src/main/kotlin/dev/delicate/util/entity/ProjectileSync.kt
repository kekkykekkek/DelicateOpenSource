package dev.delicate.util.entity

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.TickEvent
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.phys.Vec3

/** Where the server has each projectile: a new one's client copy runs a step behind until its next position update. */
object ProjectileSync : Resettable {
    private val mc get() = Minecraft.getInstance()

    private class State(
        var last: Vec3,
        var lastMotion: Vec3,
    ) {
        var offset: Vec3? = null
    }

    private val states = Int2ObjectOpenHashMap<State>()
    private val seen = IntOpenHashSet()

    fun init() {
        // Before every module reading it on the same tick.
        EventBus.on<TickEvent>(priority = EventBus.Priority.HIGHEST) { update() }
    }

    /** The server-side position of [projectile], as far as its motion so far tells. */
    fun position(projectile: Projectile): Vec3 {
        val offset = states.get(projectile.id)?.offset ?: return projectile.position()
        return projectile.position().add(offset)
    }

    private fun update() {
        val level = mc.level ?: return states.clear()
        seen.clear()
        for (entity in level.entitiesForRendering()) {
            if (entity !is Projectile) continue
            seen.add(entity.id)
            val pos = entity.position()
            val motion = entity.deltaMovement
            val state = states.get(entity.id)
            if (state == null) {
                states.put(entity.id, State(pos, motion))
                continue
            }
            if (motion.distanceToSqr(state.lastMotion) < UNTOUCHED_SQ || motion.lengthSqr() < STILL_SQ) {
                // Motion that gravity and drag did not touch came from the server with its position: the copy is on the path.
                state.offset = null
            } else {
                // Thrown items slow before they move; arrows move first.
                val step = if (entity is AbstractArrow) state.lastMotion else motion
                val gap = state.last.add(step).subtract(pos)
                if (gap.lengthSqr() > JUMP_SQ) {
                    val total = (state.offset ?: Vec3.ZERO).add(gap)
                    state.offset = total.takeIf { it.lengthSqr() > JUMP_SQ }
                }
            }
            state.last = pos
            state.lastMotion = motion
        }
        val stale = states.keys.iterator()
        while (stale.hasNext()) if (!seen.contains(stale.nextInt())) stale.remove()
    }

    override fun onReset(reason: ResetReason) = states.clear()

    private const val JUMP_SQ = 0.0025
    private const val STILL_SQ = 1.0e-4

    /** Gravity alone changes a flying projectile's motion by 0.03 or more a tick; the wire format rounds far less. */
    private const val UNTOUCHED_SQ = 2.5e-5
}
