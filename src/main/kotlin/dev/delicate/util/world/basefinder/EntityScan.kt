package dev.delicate.util.world.basefinder

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.OwnableEntity
import net.minecraft.world.entity.animal.Animal
import net.minecraft.world.entity.animal.axolotl.Axolotl
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.decoration.ItemFrame
import net.minecraft.world.entity.npc.villager.AbstractVillager
import net.minecraft.world.entity.npc.villager.VillagerDataHolder
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3

/**
 * Entity clues among what the server tracks around you: item frames, ender pearls held still, named mobs, traded
 * villagers and crowds. Sampled now and then; a pearl must hold still across samples to count.
 */
class EntityScan {
    /** One chunk's entity clues in a sample. */
    class Seen {
        val tally = ClueTally()
        val box = BlockBox()
    }

    private class PearlTrack(
        val start: Vec3,
        val since: Int,
    )

    private val pearls = Int2ObjectOpenHashMap<PearlTrack>()
    private val livePearls = IntOpenHashSet()
    private val crowds = Long2IntOpenHashMap()
    private val crowdAt = Long2ObjectOpenHashMap<Entity>()

    /** Clears what it was tracking, as on a world change. */
    fun reset() {
        pearls.clear()
    }

    /**
     * Samples every entity the client knows. [skip] says which chunks to ignore (spawn, highways); [tick] is the game
     * tick, for how long a pearl has held still.
     */
    fun sample(
        level: ClientLevel,
        self: LocalPlayer,
        tick: Int,
        crowdSize: Int,
        skip: (Int, Int) -> Boolean,
    ): Long2ObjectOpenHashMap<Seen> {
        val out = Long2ObjectOpenHashMap<Seen>()
        val end = Place.of(level) == Place.END
        livePearls.clear()
        crowds.clear()
        crowdAt.clear()

        for (entity in level.entitiesForRendering()) {
            if (entity === self || isYours(entity, self)) continue
            val cx = entity.blockX shr 4
            val cz = entity.blockZ shr 4
            if (skip(cx, cz)) continue
            val key = BaseAreas.key(cx, cz)

            fun add(clue: Clue) {
                val seen = out.getOrPut(key) { Seen() }
                seen.tally.add(clue, clue.strict)
                seen.box.include(entity.blockX, entity.blockY, entity.blockZ)
            }

            when (entity) {
                is ItemFrame -> {
                    val item = entity.item
                    // End ships hang one frame with an elytra; one emptied by a looter is just as natural.
                    if (!(end && (item.isEmpty || item.`is`(Items.ELYTRA)))) add(Clue.ITEM_FRAME)
                }

                is ThrownEnderpearl -> {
                    livePearls.add(entity.id)
                    if (heldStill(entity, tick)) add(Clue.PEARL)
                }

                is Player -> {}

                is LivingEntity -> {
                    if (entity.hasCustomName()) add(Clue.NAMED)
                    if (entity is VillagerDataHolder && entity.villagerData.level() > 1) add(Clue.TRADED)
                }
            }
            if (crowded(entity)) {
                crowds.addTo(key, 1)
                crowdAt.putIfAbsent(key, entity)
            }
        }

        pearls.keys.retainAll(livePearls)

        val iterator = crowds.long2IntEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (crowdSize <= 0 || entry.intValue < crowdSize) continue
            val seen = out.getOrPut(entry.longKey) { Seen() }
            seen.tally.add(Clue.CROWD, false, if (entry.intValue >= crowdSize * 2) 2 else 1)
            crowdAt.get(entry.longKey)?.let { seen.box.include(it.blockX, it.blockY, it.blockZ) }
        }
        return out
    }

    /** A thrown pearl that has stayed within a block of where it was first seen for a while: a stasis chamber. */
    private fun heldStill(
        pearl: ThrownEnderpearl,
        tick: Int,
    ): Boolean {
        val track = pearls.get(pearl.id)
        val position = pearl.position()
        if (track == null || track.start.distanceToSqr(position) > STILL_DISTANCE_SQ) {
            pearls.put(pearl.id, PearlTrack(position, tick))
            return false
        }
        return tick - track.since >= STILL_TICKS
    }

    /** Your own pearls, pets, mounts and passengers say nothing about anyone else. */
    private fun isYours(
        entity: Entity,
        self: LocalPlayer,
    ): Boolean {
        if (entity is ThrownEnderpearl && entity.owner?.uuid == self.uuid) return true
        if (entity is OwnableEntity && entity.owner?.uuid == self.uuid) return true
        if (self.vehicle === entity || entity.vehicle === self) return true
        return entity.hasPassenger(self)
    }

    /** What a farm, a pen or a trading hall is full of; fish, squid, bats and axolotls are left out as they gather alone. */
    private fun crowded(entity: Entity): Boolean = when (entity) {
        is Axolotl -> false
        is Animal, is AbstractVillager, is AbstractMinecart, is AbstractBoat, is ArmorStand -> true
        else -> false
    }

    private companion object {
        const val STILL_TICKS = 40
        const val STILL_DISTANCE_SQ = 1.0
    }
}
