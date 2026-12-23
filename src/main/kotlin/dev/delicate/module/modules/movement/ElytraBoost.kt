package dev.delicate.module.modules.movement

import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.alias
import dev.delicate.util.input.Keys
import dev.delicate.util.player.ElytraHelper
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import net.minecraft.world.effect.MobEffects
import kotlin.math.sqrt

class ElytraBoost :
    Module(
        name = "ElytraBoost",
        description = "Automatic elytra takeoff and firework boosts, without faking any movement",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val autoTakeoff = bool("Auto Takeoff", "Start gliding automatically once airborne with an elytra", true)
    val autoRocket = bool("Auto Rocket", "Use fireworks to keep your speed up", true)

    val minSpeed = float("Min Speed", "Boost when horizontal speed drops below this (blocks/tick)", 1f, 0.1f, 3f)
    val altitudeFloor = int("Altitude Floor", "Always boost below this Y (0 = off)", 0, 0, 320)
    val rocketDelay = int("Rocket Delay", "Minimum ms between rockets", 1500, 250, 8000)

    val preferOffhand = bool("Prefer Offhand", "Use a rocket from the offhand when there is one", true)
    val silent = bool("Silent", "Swap slots by packet only when using a hotbar rocket", true)

    val guard = bool("Guard", "Stop when the elytra is nearly broken", true)
    val guardAt = int("Guard At", "Durability remaining to bail out at", 10, 1, 100).alias("GuardAt")

    val warnEmpty = bool("Warn Empty", "Tell you when you run out of rockets", true)

    private var lastRocket = 0L
    private var lastTakeoff = 0L
    private var rocketsUsed = 0
    private var warnedEmpty = false

    private val takeoff = ElytraHelper.Takeoff()

    override fun onEnable() {
        reset()

        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            takeoff.onInput(event, player)
        }

        // Tick start, not TickEvent (Grim `Post`).
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent

            if (!ElytraHelper.isWearing(player)) return@onEvent

            if (guard.value && ElytraHelper.durabilityLeft(player) <= guardAt.value) {
                mc.player?.displayClientMessage(Component.literal("ElytraBoost: elytra nearly broken, disabling"), false)
                disable()
                return@onEvent
            }

            if (!player.isFallFlying) {
                if (autoTakeoff.value) tryTakeoff(player)
                return@onEvent
            }

            if (autoRocket.value) tryRocket(player)
        }
    }

    private fun tryTakeoff(player: LocalPlayer) {
        if (!ElytraHelper.canDeploy(player)) return
        if (player.hasEffect(MobEffects.LEVITATION)) return

        val now = System.currentTimeMillis()
        if (now - lastTakeoff < TAKEOFF_COOLDOWN) return
        lastTakeoff = now

        takeoff.request()
    }

    private fun tryRocket(player: LocalPlayer) {
        val now = System.currentTimeMillis()
        if (now - lastRocket < rocketDelay.value) return

        if (!needsBoost(player)) return
        // Held back for this tick (a bite in hand, a swap that may not go yet): not out of rockets.
        if (ElytraHelper.rocketHeldBack(player, preferOffhand.value, silent.value)) return

        if (!ElytraHelper.useRocket(player, preferOffhand.value, silent.value)) {
            if (warnEmpty.value && !warnedEmpty) {
                warnedEmpty = true
                player.displayClientMessage(Component.literal("ElytraBoost: out of fireworks"), true)
            }
            return
        }

        warnedEmpty = false
        lastRocket = now
        rocketsUsed++
    }

    private fun needsBoost(player: LocalPlayer): Boolean {
        if (altitudeFloor.value > 0 && player.y < altitudeFloor.value) return true

        val velocity = player.deltaMovement
        val horizontal = sqrt(velocity.x * velocity.x + velocity.z * velocity.z)
        return horizontal < minSpeed.value
    }

    private fun reset() {
        lastRocket = 0L
        lastTakeoff = 0L
        rocketsUsed = 0
        warnedEmpty = false
        takeoff.cancel()
    }

    override fun onDisable() {
        if (rocketsUsed > 0) {
            mc.player?.displayClientMessage(Component.literal("ElytraBoost: used $rocketsUsed rockets"), true)
        }
        reset()
    }

    override fun onReset(reason: ResetReason) = reset()

    private companion object {
        const val TAKEOFF_COOLDOWN = 250L
    }
}
