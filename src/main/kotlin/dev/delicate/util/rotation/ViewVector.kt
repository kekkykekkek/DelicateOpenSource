package dev.delicate.util.rotation

import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3

/**
 * The unit look vector for a pitch ([xRot]) and yaw ([yRot]) in degrees, as vanilla's
 * `Entity.calculateViewVector` works it out. 26.3 made that static; 1.21.11 keeps it an
 * instance method, so this stands in wherever there is no entity to call it on.
 */
fun viewVector(
    xRot: Float,
    yRot: Float,
): Vec3 {
    val pitch = xRot * (Math.PI.toFloat() / 180f)
    val yaw = -yRot * (Math.PI.toFloat() / 180f)
    val cosYaw = Mth.cos(yaw.toDouble())
    val sinYaw = Mth.sin(yaw.toDouble())
    val cosPitch = Mth.cos(pitch.toDouble())
    val sinPitch = Mth.sin(pitch.toDouble())
    return Vec3((sinYaw * cosPitch).toDouble(), (-sinPitch).toDouble(), (cosYaw * cosPitch).toDouble())
}
