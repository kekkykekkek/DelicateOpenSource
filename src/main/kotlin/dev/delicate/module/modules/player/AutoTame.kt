package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.interact
import dev.delicate.util.Timer
import dev.delicate.util.player.EntityInteractor
import dev.delicate.util.player.InventoryManager
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.TamableAnimal
import net.minecraft.world.entity.animal.feline.Cat
import net.minecraft.world.entity.animal.parrot.Parrot
import net.minecraft.world.entity.animal.wolf.Wolf
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.EntityHitResult

/** Feeds untamed wolves, cats and parrots the item that tames them until they are yours. */
class AutoTame :
    Module(
        name = "AutoTame",
        description = "Tames nearby wolves, cats and parrots with the bones, fish or seeds in your hotbar",
        category = Category.PLAYER,
    ) {
    private val wolves = bool("Wolves", "Bones on wolves that are not angry", true)
    private val cats = bool("Cats", "Raw cod or salmon on stray cats", true)
    private val parrots = bool("Parrots", "Seeds on parrots", true)
    private val range = float("Range", "How far an animal may be", 4f, 1f, 6f)
    private val delay = int("Delay", "Milliseconds between feedings", 300, 50, 2000)

    private val timer = Timer()
    private val interactor = EntityInteractor(this)
    private var slot = -1

    override fun onEnable() {
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            val rangeSq = range.value.toDouble() * range.value

            if (interactor.tick(player, rangeSq, { untamed(it) }) { feed(it) }) return@onEvent
            if (!timer.passed(delay.value.toLong())) return@onEvent

            for (entity in level.entitiesForRendering()) {
                if (entity !is TamableAnimal || player.distanceToSqr(entity) > rangeSq || !untamed(entity)) continue
                val food = InventoryManager.findHotbarSlot { tames(entity, it) }
                if (food < 0 || InventoryManager.blocked(food)) continue
                slot = food
                interactor.begin(entity)
                return@onEvent
            }
        }
    }

    override fun onDisable() = interactor.cancel()

    private fun feed(entity: Entity) {
        val player = mc.player ?: return
        InventoryManager.swapUnlessHeld(slot) {
            mc.gameMode?.interact(player, entity, EntityHitResult(entity), InteractionHand.MAIN_HAND)
        }
        timer.reset()
    }

    private fun untamed(entity: Entity): Boolean {
        if (entity !is TamableAnimal || !entity.isAlive || entity.isTame) return false
        return when (entity) {
            is Wolf -> wolves.value && !entity.isAngry
            is Cat -> cats.value
            is Parrot -> parrots.value
            else -> false
        }
    }

    private fun tames(
        entity: TamableAnimal,
        stack: ItemStack,
    ): Boolean = when (entity) {
        is Wolf -> stack.`is`(Items.BONE)
        is Cat -> stack.`is`(ItemTags.CAT_FOOD)
        is Parrot -> stack.`is`(ItemTags.PARROT_FOOD)
        else -> false
    }
}
