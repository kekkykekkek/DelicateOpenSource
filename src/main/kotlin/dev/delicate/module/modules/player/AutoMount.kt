package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.interact
import dev.delicate.util.Timer
import dev.delicate.util.player.EntityInteractor
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.animal.camel.Camel
import net.minecraft.world.entity.animal.equine.AbstractHorse
import net.minecraft.world.entity.animal.equine.Llama
import net.minecraft.world.entity.animal.pig.Pig
import net.minecraft.world.entity.monster.Strider
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart
import net.minecraft.world.phys.EntityHitResult

/** Gets back on the nearest thing you can ride whenever you are not riding. */
class AutoMount :
    Module(
        name = "AutoMount",
        description = "Mounts the nearest boat, minecart, horse, pig or strider",
        category = Category.PLAYER,
    ) {
    private val boats = bool("Boats", "Mount boats and rafts", true)
    private val minecarts = bool("Minecarts", "Mount minecarts", false)
    private val horses = bool("Horses", "Mount tame horses, donkeys, mules, camels and llamas", true)
    private val pigs = bool("Pigs", "Mount saddled pigs and striders", false)
    private val range = float("Range", "How far to reach", 3f, 1f, 3f)
    private val delay = int("Delay", "Milliseconds between attempts", 500, 50, 3000)
    private val notSneaking = bool("Pause On Sneak", "Stay off while you hold sneak", true)

    private val timer = Timer()
    private val interactor = EntityInteractor(this)

    override fun onEnable() {
        onEvent<PreTickEvent> {
            val player = mc.player ?: return@onEvent
            val level = mc.level ?: return@onEvent
            if (player.isPassenger() || (notSneaking.value && player.isShiftKeyDown)) {
                interactor.cancel()
                return@onEvent
            }
            val rangeSq = range.value * range.value.toDouble()

            if (interactor.tick(player, rangeSq, { rideable(it) && it.passengers.isEmpty() }) { entity ->
                    mc.gameMode?.interact(player, entity, EntityHitResult(entity), InteractionHand.MAIN_HAND)
                    timer.reset()
                }
            ) {
                return@onEvent
            }
            if (!timer.passed(delay.value.toLong())) return@onEvent

            val nearest =
                level
                    .entitiesForRendering()
                    .filter { it !== player && rideable(it) && it.passengers.isEmpty() && player.distanceToSqr(it) <= rangeSq }
                    .minByOrNull { player.distanceToSqr(it) }
                    ?: return@onEvent
            interactor.begin(nearest)
        }
    }

    override fun onDisable() = interactor.cancel()

    private fun rideable(entity: Entity): Boolean = when (entity) {
        is AbstractBoat -> boats.value
        is AbstractMinecart -> minecarts.value && entity.isRideable
        is Llama -> horses.value && entity.isTamed
        is Camel -> horses.value && entity.isTamed
        is AbstractHorse -> horses.value && entity.isTamed && !entity.isBaby
        is Pig -> pigs.value && entity.isSaddled
        is Strider -> pigs.value && entity.isSaddled
        else -> false
    }
}
