package dev.delicate.util.combat

import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * SpearGun's Lock View: keeps your view on the target through a chase. The silent server aim jumps about up close, so
 * this eases onto where the target is drawn at a capped turn rate instead.
 */
class ChaseView {
    /** Game time of the last frame, in ticks; NaN while not holding the view. */
    private var clock = Double.NaN

    fun release() {
        clock = Double.NaN
    }

    /** Turns [player]'s view one frame toward [target]; [partial] is the frame's progress through the tick. */
    fun frame(
        player: LocalPlayer,
        target: Entity,
        partial: Float,
    ) {
        // Game time rather than the wall clock: a frame's turn matches the chase, also through lag and pauses.
        val now = player.tickCount + partial.toDouble()
        val seconds = if (clock.isNaN() || now < clock) 0.0 else ((now - clock) * SECONDS_PER_TICK).coerceAtMost(MAX_FRAME_SECONDS)
        clock = now
        if (seconds <= 0.0) return

        val eye = player.getEyePosition(partial)
        val toTarget = target.getPosition(partial).add(0.0, target.bbHeight / 2.0, 0.0).subtract(eye)
        val (yaw, pitch) = RotationUtil.rotationsTo(Vec3.ZERO, toTarget)

        val share = (1.0 - exp(-seconds / EASE_SECONDS)).toFloat()
        val cap = (MAX_TURN_PER_SECOND * seconds).toFloat()
        // Passing right over or under it, its yaw swings round however little it moves: hold the yaw until it is clear.
        val level = sqrt(toTarget.x * toTarget.x + toTarget.z * toTarget.z)
        val turnYaw = if (level < MIN_LEVEL_DISTANCE) 0f else (Mth.wrapDegrees(yaw - player.yRot) * share).coerceIn(-cap, cap)
        val turnPitch = ((pitch - player.xRot) * share).coerceIn(-cap, cap)

        // As a mouse turn does it, so the camera, the body and the hand all follow smoothly.
        player.yRot += turnYaw
        player.yRotO += turnYaw
        val newPitch = (player.xRot + turnPitch).coerceIn(-90f, 90f)
        player.xRotO += newPitch - player.xRot
        player.xRot = newPitch
    }

    private companion object {
        const val SECONDS_PER_TICK = 0.05

        /** A hitch longer than this is not caught up on, so it cannot swing the view across. */
        const val MAX_FRAME_SECONDS = 0.1

        /** The view closes about two thirds of the way in this long. */
        const val EASE_SECONDS = 0.1

        const val MAX_TURN_PER_SECOND = 360.0

        /** Nearer than this across (blocks), the target is too nearly straight above or below to turn toward. */
        const val MIN_LEVEL_DISTANCE = 1.5
    }
}
