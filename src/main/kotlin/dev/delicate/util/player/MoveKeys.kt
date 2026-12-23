package dev.delicate.util.player

import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Movement keys as a player holds them: the eight directions WASD makes, never a fraction of one. */
object MoveKeys {
    /**
     * The forward and sideways impulses (each -1, 0 or 1, sideways positive to the left) of the keys that carry you
     * closest to [dir] while facing [yaw].
     */
    fun toward(
        yaw: Float,
        dir: Vec3,
    ): Pair<Float, Float> {
        val rad = Math.toRadians(yaw.toDouble())
        val sinYaw = sin(rad)
        val cosYaw = cos(rad)
        var best = 0f to 0f
        var bestDot = Double.NEGATIVE_INFINITY
        for (f in -1..1) {
            for (s in -1..1) {
                if (f == 0 && s == 0) continue
                val x = s * cosYaw - f * sinYaw
                val z = f * cosYaw + s * sinYaw
                val dot = (x * dir.x + z * dir.z) / hypot(x, z)
                if (dot > bestDot) {
                    bestDot = dot
                    best = f.toFloat() to s.toFloat()
                }
            }
        }
        return best
    }
}
