package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.input.Keys
import dev.delicate.util.player.MoveInput
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.effect.MobEffects
import kotlin.math.max

class Strafe :
    Module(
        name = "Strafe",
        description = "Modifies and redirects movement velocity toward your input direction (not Grim)",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val mode =
        enum(
            "Mode",
            listOf(MODE_NORMAL, MODE_BOOST, MODE_CUSTOM),
            0,
            "Normal redirects and preserves speed, Boost adds jump momentum, Custom sets fixed speed",
        )

    val speed =
        float(
            "Speed",
            "Target horizontal speed in blocks per tick",
            0.2873f,
            0.1f,
            1.5f,
        ).visibleWhen { mode.current == MODE_CUSTOM }

    val minSpeed =
        float(
            "Min Speed",
            "Minimum base speed floor to prevent decelerating",
            0.2873f,
            0.1f,
            1.0f,
        ).visibleWhen { mode.current != MODE_CUSTOM }

    val jumpBoost =
        float(
            "Jump Boost",
            "Extra speed impulse added when jumping",
            0.2f,
            0.0f,
            1.0f,
        ).visibleWhen { mode.current == MODE_BOOST }

    val autoJump = bool("Auto Jump", "Automatically jump when moving on ground", true)
    val inAirOnly = bool("In Air Only", "Only redirect motion while airborne", false)
    val pauseOnSneak = bool("Pause Sneak", "Disable while sneaking", true)
    val pauseOnUse = bool("Pause Use", "Disable while using an item", true)
    val pauseInLiquid = bool("Pause Liquid", "Disable while in water or lava", true)

    override fun onEnable() {
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent

            if (!event.hasInput) return@onEvent
            if (pauseOnSneak.value && event.sneak) return@onEvent
            if (pauseOnUse.value && player.isUsingItem) return@onEvent
            if (player.isFallFlying || player.isPassenger() || player.onClimbable()) return@onEvent
            if (pauseInLiquid.value && (player.isInWater || player.isInLava)) return@onEvent

            if (autoJump.value && player.onGround()) {
                event.jump = true
            }

            if (inAirOnly.value && player.onGround()) return@onEvent

            val (dirX, dirZ) = MoveInput.direction(event.forward, event.sideways, RotationManager.cameraYaw(player))
                ?: return@onEvent

            val currentHorizontal = MoveInput.horizontalSpeed(player)
            val baseSpeed = getBaseSpeed(player)

            val targetSpeed =
                when (mode.current) {
                    MODE_CUSTOM -> speed.value.toDouble()

                    MODE_BOOST -> {
                        val base = max(currentHorizontal, max(baseSpeed, minSpeed.value.toDouble()))
                        if (player.onGround() && event.jump) {
                            base + jumpBoost.value.toDouble()
                        } else {
                            base
                        }
                    }

                    else -> max(currentHorizontal, max(baseSpeed, minSpeed.value.toDouble()))
                }

            MoveInput.setHorizontal(player, dirX, dirZ, targetSpeed)
        }
    }

    private fun getBaseSpeed(player: LocalPlayer): Double {
        var base = 0.2873
        player.getEffect(MobEffects.SPEED)?.let {
            base *= 1.0 + 0.2 * (it.amplifier + 1)
        }
        player.getEffect(MobEffects.SLOWNESS)?.let {
            base *= 1.0 - 0.15 * (it.amplifier + 1)
        }
        return base
    }

    private companion object {
        const val MODE_NORMAL = "Normal"
        const val MODE_BOOST = "Boost"
        const val MODE_CUSTOM = "Custom"
    }
}
