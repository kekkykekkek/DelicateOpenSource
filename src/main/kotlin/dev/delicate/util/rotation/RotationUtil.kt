package dev.delicate.util.rotation

import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.sqrt

/** Shared yaw/pitch math, so every module handles eye height the same way. */
object RotationUtil {
    /** Returns (yaw, pitch) in degrees to look from [from] toward [to]. */
    fun rotationsTo(
        from: Vec3,
        to: Vec3,
    ): Pair<Float, Float> {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val dz = to.z - from.z
        val yaw = Math.toDegrees(atan2(dz, dx)).toFloat() - 90f
        val pitch = -Math.toDegrees(atan2(dy, sqrt(dx * dx + dz * dz))).toFloat()
        return yaw to pitch
    }

    /** Yaw in degrees from one horizontal position to another. */
    fun yawTo(
        fromX: Double,
        fromZ: Double,
        toX: Double,
        toZ: Double,
    ): Float = Math.toDegrees(atan2(toZ - fromZ, toX - fromX)).toFloat() - 90f
}
