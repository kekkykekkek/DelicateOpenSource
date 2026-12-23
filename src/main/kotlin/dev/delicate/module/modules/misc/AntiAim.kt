package dev.delicate.module.modules.misc

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import kotlin.random.Random

/** Shows other players a head that spins, twitches or looks away. */
class AntiAim :
    Module(
        name = "AntiAim",
        description = "Spins or jitters the rotation other players see, without moving your camera",
        category = Category.MISC,
    ) {
    private val yawMode = enum("Yaw", listOf("Spin", "Jitter", "Backwards", "Random", "Off"), 0, "What your body does")
    private val spinSpeed = float("Spin Speed", "Degrees per tick", 30f, 5f, 90f).visibleWhen { yawMode.value == YAW_SPIN }
    private val jitterAngle =
        float("Jitter Angle", "Degrees either side of your view", 45f, 5f, 90f).visibleWhen { yawMode.value == YAW_JITTER }
    private val pitchMode = enum("Pitch", listOf("Keep", "Down", "Up", "Zero", "Jitter", "Random"), 1, "What your head does")
    private val pauseInteract = bool("Pause Interact", "Look where you look while attacking or using an item", true)

    private var spinYaw = 0f
    private var flip = false
    private var pausedTicks = 0

    override fun onEnable() {
        spinYaw = mc.player?.yRot ?: 0f
        pausedTicks = 0

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val camYaw = RotationManager.cameraYaw(player)
            val camPitch = RotationManager.cameraPitch(player)

            if (pauseInteract.value && interacting(player)) pausedTicks = PAUSE_TICKS
            if (pausedTicks > 0) {
                pausedTicks--
                RotationManager.submit(this, camYaw, camPitch, PRIORITY, RotationManager.INSTANT_SPEED)
                return@onEvent
            }

            flip = !flip
            val yaw =
                when (yawMode.value) {
                    YAW_SPIN -> {
                        spinYaw += spinSpeed.value
                        if (spinYaw - camYaw > 360f) spinYaw -= 360f
                        spinYaw
                    }

                    YAW_JITTER -> camYaw + if (flip) jitterAngle.value else -jitterAngle.value

                    YAW_BACKWARDS -> camYaw + 180f

                    YAW_RANDOM -> camYaw + Random.nextFloat() * 360f - 180f

                    else -> camYaw
                }
            val pitch =
                when (pitchMode.value) {
                    PITCH_DOWN -> 90f
                    PITCH_UP -> -90f
                    PITCH_ZERO -> 0f
                    PITCH_JITTER -> if (flip) 90f else -90f
                    PITCH_RANDOM -> Random.nextFloat() * 180f - 90f
                    else -> camPitch
                }
            RotationManager.submit(this, yaw, pitch, PRIORITY, RotationManager.INSTANT_SPEED)
        }
    }

    override fun onDisable() = RotationManager.withdraw(this)

    private fun interacting(player: LocalPlayer): Boolean = mc.options.keyAttack.isDown || mc.options.keyUse.isDown || player.isUsingItem

    private companion object {
        /** Below every other rotation, so anything that has to aim wins. */
        const val PRIORITY = -100
        const val PAUSE_TICKS = 3

        const val YAW_SPIN = 0
        const val YAW_JITTER = 1
        const val YAW_BACKWARDS = 2
        const val YAW_RANDOM = 3

        const val PITCH_DOWN = 1
        const val PITCH_UP = 2
        const val PITCH_ZERO = 3
        const val PITCH_JITTER = 4
        const val PITCH_RANDOM = 5
    }
}
