package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.TridentItem
import net.minecraft.world.item.enchantment.EnchantmentHelper

/** Multiplies a riptide trident's launch, releases it on charge, and aims it. */
class TridentBoost :
    Module(
        name = "TridentBoost",
        description = "Riptide tridents launch further (Boost is not Grim), let go by themselves and fly at a set pitch",
        category = Category.MOVEMENT,
    ) {
    private val boost = float("Boost", "How many times the riptide launch to fly. 1 is vanilla (not Grim above 1)", 2f, 1f, 5f)
    private val autoRelease = bool("Auto Release", "Let go of a riptide trident the moment it is charged", false)
    private val pitchLock =
        bool("Pitch Lock", "Charge and launch at a set pitch whatever you look at; the server and your screen agree (Grim-safe)", false)
            .visibleWhen { autoRelease.value }
    private val pitch = float("Pitch", "Launch pitch. Negative climbs", -15f, -90f, 90f).visibleWhen { autoRelease.value && pitchLock.value }

    /** The current spin has had its boost; the next starts fresh. */
    private var boosted = false

    /** The camera's own yaw, read where it is not the server's. */
    private var cameraYaw = Float.NaN

    override fun onEnable() {
        boosted = false
        cameraYaw = Float.NaN
        onEvent<MovementInputEvent> {
            mc.player?.let { cameraYaw = RotationManager.cameraYaw(it) }
        }
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            when {
                locking() -> cycle(player)
                autoRelease.value -> releaseCharged(player)
            }
            if (!player.isAutoSpinAttack) {
                boosted = false
                return@onEvent
            }
            if (boosted) return@onEvent
            boosted = true
            if (boost.value > 1f) player.deltaMovement = player.deltaMovement.scale(boost.value.toDouble())
        }
    }

    private fun locking() = autoRelease.value && pitchLock.value

    /** Pitch Lock's answer for vanilla's own right-click: it starts every use itself, under the held look (Grim BadPacketsJ). */
    fun holdsBack(
        player: Player,
        hand: InteractionHand,
    ): Boolean = enabled && locking() && player === mc.player && riptide(player, hand)

    /** Pitch Lock: look, charge, release and spin all under one held rotation, so every packet agrees on it. */
    private fun cycle(player: LocalPlayer) {
        val hand = InteractionHand.entries.firstOrNull { riptide(player, it) }
        val wanted = hand != null && mc.options.keyUse.isDown && player.isInWaterOrRain && !player.isPassenger()
        val charging = player.isUsingItem && player.useItem.item is TridentItem
        if (!wanted && !charging && !player.isAutoSpinAttack) {
            RotationManager.withdraw(this)
            return
        }
        val yaw = if (cameraYaw.isNaN()) player.yRot else cameraYaw
        RotationManager.submit(this, yaw, pitch.value, CombatPriority.UTILITY, RotationManager.INSTANT_SPEED, silent = true)
        if (!RotationManager.isSettled(this)) return
        val gameMode = mc.gameMode ?: return
        when {
            charging -> if (player.ticksUsingItem >= CHARGE_TICKS) gameMode.releaseUsingItem(player)
            wanted && !player.isAutoSpinAttack -> gameMode.useItem(player, hand)
        }
    }

    private fun releaseCharged(player: LocalPlayer) {
        val stack = player.useItem
        if (!player.isUsingItem || stack.item !is TridentItem || !player.isInWaterOrRain || player.isPassenger()) return
        if (EnchantmentHelper.getTridentSpinAttackStrength(stack, player) <= 0f) return
        if (player.ticksUsingItem >= CHARGE_TICKS) mc.gameMode?.releaseUsingItem(player)
    }

    private fun riptide(
        player: Player,
        hand: InteractionHand,
    ): Boolean {
        val stack = player.getItemInHand(hand)
        return stack.item is TridentItem && EnchantmentHelper.getTridentSpinAttackStrength(stack, player) > 0f
    }

    override fun onDisable() {
        RotationManager.withdraw(this)
    }

    private companion object {
        /** `TridentItem.THROW_THRESHOLD_TIME`. */
        const val CHARGE_TICKS = 10
    }
}
