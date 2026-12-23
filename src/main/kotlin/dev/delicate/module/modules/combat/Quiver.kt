package dev.delicate.module.modules.combat

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import net.minecraft.core.component.DataComponents
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffectCategory
import net.minecraft.world.item.BowItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** Shoots your helpful tipped arrows straight up so they land on you. */
class Quiver :
    Module(
        name = "Quiver",
        description = "Shoots your beneficial tipped arrows up so they land on you",
        category = Category.COMBAT,
    ) {
    private val chargeTicks = int("Charge", "Ticks to draw; a light shot comes straight back down", 3, 3, 10)
    private val cooldown = int("Cooldown", "Seconds between arrows", 2, 1, 20)
    private val onlyStill = bool("Only Standing", "Only shoot while standing still, or the arrow misses you", true)
    private val auto = bool("Automatic", "Keep shooting while there is a helpful arrow you lack; off shoots one and turns off", true)

    private enum class Stage { IDLE, AIMING, DRAWING }

    private var stage = Stage.IDLE
    private var stageTicks = 0
    private var lastShot = 0L

    override fun onEnable() {
        stage = Stage.IDLE
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent stop()
            val gameMode = event.mc.gameMode ?: return@onEvent stop()
            val bowSlot = InventoryManager.findHotbarSlot { it.item is BowItem }

            when (stage) {
                Stage.IDLE -> {
                    if (bowSlot == -1 || System.currentTimeMillis() - lastShot < cooldown.value * 1000L) return@onEvent
                    if (onlyStill.value && player.deltaMovement.horizontalDistanceSqr() > STILL_SPEED_SQR) return@onEvent
                    val bow = player.inventory.getItem(bowSlot)
                    if (!worthShooting(player.getProjectile(bow), player)) {
                        if (!auto.value) disable()
                        return@onEvent
                    }
                    InventoryManager.requestSlot(this, bowSlot, SLOT_PRIORITY)
                    stage = Stage.AIMING
                    stageTicks = 0
                }

                Stage.AIMING -> {
                    RotationManager.submit(this, player.yRot, -90f, priority = ROTATION_PRIORITY, silent = true)
                    if (++stageTicks > AIM_TIMEOUT) return@onEvent stop()
                    if (player.inventory.selectedSlot != bowSlot || !RotationManager.isSettled(this)) return@onEvent
                    // With the look already on the player, as vanilla uses items at the start of a tick.
                    gameMode.useItem(player, InteractionHand.MAIN_HAND)
                    event.mc.options.keyUse.isDown = true
                    stage = Stage.DRAWING
                    stageTicks = 0
                }

                Stage.DRAWING -> {
                    RotationManager.submit(this, player.yRot, -90f, priority = ROTATION_PRIORITY, silent = true)
                    if (!player.isUsingItem) return@onEvent stop()
                    if (++stageTicks < chargeTicks.value) return@onEvent
                    gameMode.releaseUsingItem(player)
                    lastShot = System.currentTimeMillis()
                    stop()
                    if (!auto.value) disable()
                }
            }
        }
    }

    override fun onDisable() = stop()

    private fun stop() {
        if (stage == Stage.DRAWING) mc.options.keyUse.isDown = false
        stage = Stage.IDLE
        stageTicks = 0
        InventoryManager.releaseSlot(this)
        RotationManager.withdraw(this)
    }

    /** A tipped arrow with at least one beneficial effect you do not already have. */
    private fun worthShooting(
        arrow: ItemStack,
        player: net.minecraft.world.entity.player.Player,
    ): Boolean {
        if (!arrow.`is`(Items.TIPPED_ARROW)) return false
        val contents = arrow.get(DataComponents.POTION_CONTENTS) ?: return false
        val effects = contents.allEffects.toList()
        // One harmful effect spoils the arrow, whatever else is on it.
        if (effects.isEmpty() || effects.any { it.effect.value().category == MobEffectCategory.HARMFUL }) return false
        return effects.any { !player.hasEffect(it.effect) }
    }

    private companion object {
        const val SLOT_PRIORITY = 30
        const val ROTATION_PRIORITY = CombatPriority.QUIVER
        const val AIM_TIMEOUT = 20
        const val STILL_SPEED_SQR = 0.0025
    }
}
