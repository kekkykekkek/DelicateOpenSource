package dev.delicate.util.player

import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/**
 * The spot a hover stopped at. [toward] is the velocity back to it, which recovers what a Grim hover loses while it
 * sinks and drifts between rockets.
 */
class HoverHold {
    @Volatile private var spot: Vec3? = null

    fun reset() {
        spot = null
    }

    /**
     * The velocity from [position] back to the spot, at most [horizontal] across and [vertical] up or down. The spot is
     * set on the first tick it [holds] and forgotten when it does not (null).
     */
    fun toward(
        position: Vec3,
        holds: Boolean,
        horizontal: Double,
        vertical: Double,
    ): Vec3? {
        if (!holds) {
            spot = null
            return null
        }
        val at = spot
        // Farther off than a gap's drift, something else moved us (a long glide with no rocket, say): hold here instead.
        if (at == null || at.distanceTo(position) > MAX_RETURN) {
            spot = position
            return Vec3.ZERO
        }
        val back = at.subtract(position).scale(GAIN)
        val across = sqrt(back.x * back.x + back.z * back.z)
        val scale = if (across > horizontal) horizontal / across else 1.0
        return Vec3(back.x * scale, back.y.coerceIn(-vertical, vertical), back.z * scale)
    }

    companion object {
        /** The share of the way back asked for each tick: under 1, so the hover settles on the spot without overshooting. */
        const val GAIN = 0.5

        /** The farthest from the spot the hover still heads back; a gap between rockets drifts it a block or two. */
        const val MAX_RETURN = 8.0
    }
}
