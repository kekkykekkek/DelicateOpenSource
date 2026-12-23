package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.interact
import dev.delicate.util.Timer
import dev.delicate.util.player.EntityInteractor
import dev.delicate.util.player.InventoryManager
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Shearable
import net.minecraft.world.entity.animal.cow.MushroomCow
import net.minecraft.world.entity.animal.golem.SnowGolem
import net.minecraft.world.entity.animal.sheep.Sheep
import net.minecraft.world.item.Items
import net.minecraft.world.phys.EntityHitResult

/** Shears the sheep around you. */
class AutoShear :
    Module(
        name = "AutoShear",
        description = "Shears nearby sheep with shears from your hotbar",
        category = Category.PLAYER,
    ) {
    private val range = float("Range", "How far to reach", 3f, 1f, 3f)
    private val delay = int("Delay", "Milliseconds between shears", 250, 50, 2000)
    private val mooshrooms = bool("Mooshrooms", "Also mooshrooms, which turns them into cows", false)
    private val snowGolems = bool("Snow Golems", "Also snow golems, which takes their pumpkin", false)

    private val timer = Timer()
    private val interactor = EntityInteractor(this)

    override fun onEnable() {
        onEvent<PreTickEvent> {
            val player = mc.player ?: return@onEvent
            val level = mc.level ?: return@onEvent
            val slot = InventoryManager.findHotbarSlot(Items.SHEARS)
            if (slot == -1) {
                interactor.cancel()
                return@onEvent
            }
            val rangeSq = range.value * range.value.toDouble()

            if (interactor.tick(player, rangeSq, ::wants) { entity ->
                    InventoryManager.swapUnlessHeld(slot) {
                        mc.gameMode?.interact(player, entity, EntityHitResult(entity), InteractionHand.MAIN_HAND)
                    }
                    timer.reset()
                }
            ) {
                return@onEvent
            }
            if (!timer.passed(delay.value.toLong())) return@onEvent

            val next =
                level
                    .entitiesForRendering()
                    .filter { wants(it) && player.distanceToSqr(it) <= rangeSq }
                    .minByOrNull { player.distanceToSqr(it) }
                    ?: return@onEvent
            interactor.begin(next)
        }
    }

    override fun onDisable() = interactor.cancel()

    private fun wants(entity: Entity): Boolean {
        if (entity !is Shearable || !entity.isAlive || !entity.readyForShearing()) return false
        return when (entity) {
            is Sheep -> true
            is MushroomCow -> mooshrooms.value
            is SnowGolem -> snowGolems.value
            else -> false
        }
    }
}
