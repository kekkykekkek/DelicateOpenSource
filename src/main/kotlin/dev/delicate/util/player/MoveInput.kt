package dev.delicate.util.player

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Turns the movement keys into a world direction, for the modules that set speed directly. */
object MoveInput {
    /** Unit (x, z) for [forward]/[sideways] turned by [yaw], or null with no keys held. */
    fun direction(
        forward: Float,
        sideways: Float,
        yaw: Float,
    ): Pair<Double, Double>? {
        val f = forward.toDouble()
        val s = sideways.toDouble()

        val length = sqrt(f * f + s * s)
        if (length < 1.0e-4) return null

        val radians = Math.toRadians(yaw.toDouble())
        val sinYaw = sin(radians)
        val cosYaw = cos(radians)

        val x = (s * cosYaw - f * sinYaw) / length
        val z = (f * cosYaw + s * sinYaw) / length
        return x to z
    }

    /** Sets [entity]'s horizontal motion to [speed] along ([dirX], [dirZ]), keeping its vertical motion. */
    fun setHorizontal(
        entity: Entity,
        dirX: Double,
        dirZ: Double,
        speed: Double,
    ) {
        val velocity = entity.deltaMovement
        entity.deltaMovement = Vec3(dirX * speed, velocity.y, dirZ * speed)
    }

    /** Horizontal speed of [entity] this tick, in blocks per tick. */
    fun horizontalSpeed(entity: Entity): Double = entity.deltaMovement.horizontalDistance()
}
