package dev.delicate.module.modules.combat

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** Drops a splash health potion at your feet when you are hurt. */
class AutoPot :
    Module(
        name = "AutoPot",
        description = "Throws splash healing potions when your health drops",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val health = float("Health", "Throw at or below this health", 12f, 1f, 19f)
    val delay = int("Delay", "Milliseconds between throws", 800, 0, 4000)

    val requireGround = bool("Require Ground", "Only throw with both feet down", true)
    val maxFallDistance = float("Max Fall", "Skip while falling further than this", 1f, 0f, 10f)
    val pauseOnUse = bool("Pause Use", "Do not interrupt an item you are already using", true)

    private val timer = Timer()

    override fun onEnable() {
        timer.reset()

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent

            if (player.health > health.value || player.isDeadOrDying) {
                release()
                return@onEvent
            }

            if (requireGround.value && !player.onGround()) {
                release()
                return@onEvent
            }

            if (player.fallDistance > maxFallDistance.value) {
                release()
                return@onEvent
            }

            if (pauseOnUse.value && player.isUsingItem) return@onEvent

            val slot = findPotionSlot(player)
            if (slot < 0) {
                release()
                return@onEvent
            }

            RotationManager.submit(this, player.yRot, 90f, ROTATION_PRIORITY, ROTATION_SPEED)

            if (!timer.passed(delay.value.toLong())) return@onEvent
            if (!RotationManager.isSettled(this)) return@onEvent

            InventoryManager.swap(slot) {
                event.mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
            }

            timer.reset()
        }
    }

    override fun onDisable() {
        release()
    }

    private fun release() {
        RotationManager.withdraw(this)
    }

    /** Hotbar slot holding the strongest instant-health splash potion, or -1. */
    private fun findPotionSlot(player: LocalPlayer): Int {
        var best = -1
        var bestAmplifier = -1

        for (i in 0..8) {
            val amplifier = healAmplifier(player.inventory.getItem(i))
            if (amplifier > bestAmplifier) {
                bestAmplifier = amplifier
                best = i
            }
        }

        return best
    }

    /** Amplifier of the stack's instant-health effect, or -1 if it has none. */
    private fun healAmplifier(stack: ItemStack): Int {
        if (stack.isEmpty || !stack.`is`(Items.SPLASH_POTION)) return -1

        val contents = stack.get(DataComponents.POTION_CONTENTS) ?: return -1

        var best = -1
        for (effect in contents.allEffects) {
            if (effect.effect.value() !== MobEffects.INSTANT_HEALTH.value()) continue
            if (effect.amplifier > best) best = effect.amplifier
        }

        return best
    }

    private companion object {
        const val ROTATION_PRIORITY = CombatPriority.AIM
        const val ROTATION_SPEED = 180f
    }
}
