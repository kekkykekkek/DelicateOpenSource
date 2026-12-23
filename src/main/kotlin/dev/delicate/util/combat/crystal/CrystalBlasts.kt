package dev.delicate.util.combat.crystal

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntList
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal

/**
 * Tells a crystal's explosion from any other. The server removes a crystal just before sending its explosion, so this
 * keeps where every crystal stands and, briefly, stood. [CrystalTracker] only follows crystals in reach.
 */
class CrystalBlasts {
    private class Stand(
        val x: Double,
        val y: Double,
        val z: Double,
    ) {
        var goneMs = 0L
    }

    private val stands = Int2ObjectOpenHashMap<Stand>()

    fun clear() = stands.clear()

    /** Picks up the crystals already in the world, for an owner that starts listening late. */
    fun scan(level: ClientLevel?) {
        for (entity in level?.entitiesForRendering() ?: return) spawned(entity)
    }

    fun spawned(entity: Entity) {
        if (entity is EndCrystal) stands.put(entity.id, Stand(entity.x, entity.y, entity.z))
    }

    fun removed(ids: IntList) {
        val now = System.currentTimeMillis()
        for (i in 0 until ids.size) {
            val stand = stands.get(ids.getInt(i)) ?: continue
            if (stand.goneMs == 0L) stand.goneMs = now
        }
    }

    /** Forgets crystals gone a while, and notices those that left without a removal, as on a world change. */
    fun tick(level: ClientLevel?) {
        val now = System.currentTimeMillis()
        val iterator = stands.int2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val stand = entry.value
            if (stand.goneMs == 0L && level?.getEntity(entry.intKey) !is EndCrystal) stand.goneMs = now
            if (stand.goneMs != 0L && now - stand.goneMs > MEMORY_MS) iterator.remove()
        }
    }

    /** Whether an explosion at this point is a crystal's. */
    fun isCrystal(
        x: Double,
        y: Double,
        z: Double,
    ): Boolean = stands.values.any {
        val dx = it.x - x
        val dy = it.y - y
        val dz = it.z - z
        dx * dx + dy * dy + dz * dz <= MATCH_SQ
    }

    private companion object {
        /** How long a crystal's place is kept after it went, well past the explosion that follows its removal. */
        const val MEMORY_MS = 1000L

        /** The explosion is sent at the crystal's own position; this only allows for rounding. */
        const val MATCH_SQ = 0.25
    }
}
