package dev.delicate.event.events

import it.unimi.dsi.fastutil.ints.IntList
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.animal.Animal
import net.minecraft.world.entity.player.Player

/** The server reported [entity] died (entity event 3). Client thread. */
class EntityDeathEvent(
    val entity: LivingEntity,
)

/** [player] used a totem (entity event 35). [total] is their count since the world was joined. Client thread. */
class TotemPopEvent(
    val player: Player,
    val total: Int,
)

/**
 * [animal] fell in love (entity event 18). The server never syncs love itself, so the client's isInLove() is always
 * false. Client thread.
 */
class AnimalLoveEvent(
    val animal: Animal,
)

/** [entity] has just been added to the world from a spawn packet. */
class EntitySpawnEvent(
    val entity: Entity,
)

/** The server removed these entity ids. Client thread, inside packet handling, after removal. */
class EntitiesRemovedEvent(
    val ids: IntList,
)
