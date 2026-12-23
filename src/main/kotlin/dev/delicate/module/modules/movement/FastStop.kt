package dev.delicate.module.modules.movement

import dev.delicate.event.EventBus
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.ai.attributes.Attributes
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin

/** Stops you dead when you let go of the movement keys, instead of sliding. */
class FastStop :
    Module(
        name = "FastStop",
        description = "Stop instantly when you release the movement keys",
        category = Category.MOVEMENT,
    ) {
    private val mode = enum("Mode", listOf("Strict", "Instant"), 0, "Strict counter-strafes and is Grim-safe; Instant zeroes velocity")
    private val air = bool("Air", "Brake in the air as well as on the ground", false)
    private val afterMoving =
        bool("Only After Moving", "Only brake right after you were walking, leaving knockback to Velocity", true)

    private var lastMoveTick = Int.MIN_VALUE / 2

    override fun onEnable() {
        // Low priority, so input set by AutoWalk, HoleSnap and the rest counts as moving.
        onEvent<MovementInputEvent>(EventBus.Priority.LOW) { event ->
            val player = mc.player ?: return@onEvent
            if (event.forward != 0f || event.sideways != 0f) {
                lastMoveTick = player.tickCount
                return@onEvent
            }
            if (!canBrake(player, event)) return@onEvent
            if (afterMoving.value && player.tickCount - lastMoveTick > MOVE_WINDOW) return@onEvent

            val motion = player.deltaMovement
            if (motion.x * motion.x + motion.z * motion.z < MIN_SPEED_SQ) return@onEvent

            if (mode.value == INSTANT) {
                player.setDeltaMovement(0.0, motion.y, 0.0)
            } else {
                counterStrafe(player, event, motion.x, motion.z)
            }
        }
    }

    private fun canBrake(
        player: LocalPlayer,
        event: MovementInputEvent,
    ): Boolean {
        if (player.isPassenger || player.abilities.flying || player.isFallFlying) return false
        if (player.isInWater || player.isInLava || player.onClimbable()) return false
        if (event.sneak) return false
        return player.onGround() || air.value
    }

    /**
     * Presses the key opposite the slide on each axis, but only where one tick of acceleration
     * takes off less than twice the speed left.
     */
    private fun counterStrafe(
        player: LocalPlayer,
        event: MovementInputEvent,
        vx: Double,
        vz: Double,
    ) {
        val accel = acceleration(player)
        if (accel <= 0.0) return

        // World velocity into the camera frame the input is in (inverse of getInputVector).
        val yaw = Math.toRadians(RotationManager.cameraYaw(player).toDouble())
        val s = sin(yaw)
        val c = cos(yaw)
        val strafe = vx * c + vz * s
        val forward = vz * c - vx * s

        var brakeForward = abs(forward) > accel * 0.5
        var brakeStrafe = abs(strafe) > accel * 0.5
        if (brakeForward && brakeStrafe) {
            // Diagonal input is normalised, so each axis only gets 1/sqrt(2) of it.
            val share = accel * DIAGONAL
            brakeForward = abs(forward) > share * 0.5
            brakeStrafe = abs(strafe) > share * 0.5
        }
        if (!brakeForward && !brakeStrafe) return

        event.forward = if (brakeForward) -sign(forward).toFloat() else 0f
        event.sideways = if (brakeStrafe) -sign(strafe).toFloat() else 0f
        event.sprint = false
    }

    /** What one tick of held input adds to horizontal speed, as LivingEntity.travel works it out. */
    private fun acceleration(player: LocalPlayer): Double {
        if (!player.onGround()) return if (player.isSprinting) AIR_SPRINT_ACCEL else AIR_ACCEL
        val below = player.level().getBlockState(player.blockPosBelowThatAffectsMyMovement).block.friction
        val modifier = player.getAttributeValue(Attributes.FRICTION_MODIFIER).toFloat()
        val friction = (1f - (1f - below) * modifier).coerceIn(0f, 1f)
        val speed = player.speed.toDouble()
        return if (friction > 0.6f) speed * (0.21600002 / (friction * friction * friction)) else speed
    }

    private companion object {
        const val INSTANT = 1

        /** Ticks after the last movement input that a slide still counts as yours. */
        const val MOVE_WINDOW = 10

        const val MIN_SPEED_SQ = 1.0e-4
        const val AIR_ACCEL = 0.02
        const val AIR_SPRINT_ACCEL = 0.026
        const val DIAGONAL = 0.70710677
    }
}
