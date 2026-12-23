package dev.delicate.util.player

import net.minecraft.world.phys.Vec3
import kotlin.math.max
import kotlin.math.min

/**
 * Grim's firework allowance. While we glide on a rocket, or did the tick before, movement may stray from its prediction
 * toward a box built from this look and the last, up to 1.7 per axis.
 */
object GrimFireworkBox {
    /** Grim's max firework movement per tick, on each axis. */
    const val BOOST_SCALE = 1.7

    /** Grim's per-look padding for modern clients. */
    const val TICK_SKIP_PAD = 0.05

    /** [desired] clamped into Grim's range on each axis; see [within]. */
    fun clamp(
        desired: Vec3,
        predicted: Vec3,
        start: Vec3,
        look: Vec3,
        lastLook: Vec3,
        margin: Double,
        fallback: Vec3,
    ): Vec3 = Vec3(
        within(desired.x, predicted.x, start.x, look.x, lastLook.x, margin, fallback.x),
        within(desired.y, predicted.y, start.y, look.y, lastLook.y, margin, fallback.y),
        within(desired.z, predicted.z, start.z, look.z, lastLook.z, margin, fallback.z),
    )

    /**
     * Clamps one axis to Grim's firework range: the prediction widened by the box relative to the start velocity,
     * [margin] inside it, or [fallback] when that leaves no room.
     */
    fun within(
        desired: Double,
        predicted: Double,
        start: Double,
        look: Double,
        lastLook: Double,
        margin: Double,
        fallback: Double,
    ): Double {
        val boxMin = ((min(-TICK_SKIP_PAD, look) + min(-TICK_SKIP_PAD, lastLook)) * BOOST_SCALE).coerceAtLeast(-BOOST_SCALE)
        val boxMax = ((max(TICK_SKIP_PAD, look) + max(TICK_SKIP_PAD, lastLook)) * BOOST_SCALE).coerceAtMost(BOOST_SCALE)

        val low = predicted + min(0.0, boxMin - start) + margin
        val high = predicted + max(0.0, boxMax - start) - margin

        if (low > high) return fallback
        return desired.coerceIn(low, high)
    }
}
