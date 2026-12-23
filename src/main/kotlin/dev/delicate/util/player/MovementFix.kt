package dev.delicate.util.player

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Re-picks movement keys for the server yaw so you still move where the camera points (within 22.5°). */
object MovementFix {
    /** Tie-break toward forward keys to keep sprinting. */
    private const val FORWARD_BIAS = 1.0e-3

    class Keys(
        /** +1 left, -1 right, 0 neither (`KeyboardInput` convention). */
        val strafe: Int,
        /** +1 forward, -1 backward, 0 neither. */
        val forward: Int,
    ) {
        val left get() = strafe > 0
        val right get() = strafe < 0
        val up get() = forward > 0
        val down get() = forward < 0
    }

    private val CANDIDATES =
        arrayOf(
            Keys(0, 1),
            Keys(1, 1),
            Keys(-1, 1),
            Keys(1, 0),
            Keys(-1, 0),
            Keys(0, -1),
            Keys(1, -1),
            Keys(-1, -1),
        )

    /** Keys under [physicsYaw] closest to [strafe]/[forward] under [cameraYaw]; null without input. */
    fun remap(
        strafe: Float,
        forward: Float,
        cameraYaw: Float,
        physicsYaw: Float,
    ): Keys? {
        val length = sqrt(strafe * strafe + forward * forward)
        if (length < 1.0e-5f) return null

        // Rotate intent by (camera - physics), matching Entity.getInputVector.
        val delta = Math.toRadians((cameraYaw - physicsYaw).toDouble())
        val c = cos(delta)
        val s = sin(delta)

        val x = strafe / length
        val z = forward / length
        val wantX = x * c - z * s
        val wantZ = z * c + x * s

        var best = CANDIDATES[0]
        var bestScore = Double.NEGATIVE_INFINITY

        for (candidate in CANDIDATES) {
            val norm = if (candidate.strafe != 0 && candidate.forward != 0) SQRT_HALF else 1.0
            var score = (candidate.strafe * wantX + candidate.forward * wantZ) * norm
            if (candidate.forward > 0) score += FORWARD_BIAS

            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }

        return best
    }

    private val SQRT_HALF = sqrt(0.5)
}
