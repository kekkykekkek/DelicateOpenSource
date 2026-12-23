package dev.delicate.event.events

import dev.delicate.event.Cancellable
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player

/** Posted from `ClientPlayerInteractionManager.attack` HEAD, before the attack packet leaves. */
class AttackEvent(
    val player: Player,
    val target: Entity,
    override var cancelled: Boolean = false,
) : Cancellable
