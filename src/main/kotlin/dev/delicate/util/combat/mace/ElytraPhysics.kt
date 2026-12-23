package dev.delicate.util.combat.mace

import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * How the game moves a player one tick at a time: gliding, pushed by a rocket, and falling free. Follows vanilla's
 * `LivingEntity.updateFallFlyingMovement`, `FireworkRocketEntity` and `LivingEntity.travelInAir`.
 */
object ElytraPhysics {
    /** Where a look of [yaw] and [pitch] points, as `Entity.calculateViewVector` works it out. */
    fun look(
        yaw: Float,
        pitch: Float,
    ): Vec3 {
        val pitchRad = pitch * DEGREES
        val yawRad = -yaw * DEGREES
        val cosYaw = Mth.cos(yawRad.toDouble())
        val sinYaw = Mth.sin(yawRad.toDouble())
        val cosPitch = Mth.cos(pitchRad.toDouble())
        val sinPitch = Mth.sin(pitchRad.toDouble())
        return Vec3((sinYaw * cosPitch).toDouble(), (-sinPitch).toDouble(), (cosYaw * cosPitch).toDouble())
    }

    /** The glide's velocity for the coming tick, from this tick's [motion], looking along [look] at [pitch]. */
    fun glide(
        motion: Vec3,
        look: Vec3,
        pitch: Float,
        gravity: Double,
    ): Vec3 {
        val pitchRad = pitch * DEGREES
        val lookFlat = sqrt(look.x * look.x + look.z * look.z)
        val speedFlat = motion.horizontalDistance()
        val lift = Mth.square(cos(pitchRad.toDouble()))
        var x = motion.x
        var y = motion.y + gravity * (-1.0 + lift * GRAVITY_LIFT)
        var z = motion.z
        if (y < 0.0 && lookFlat > 0.0) {
            // Falling turns into speed along the look.
            val gain = y * DIVE_GAIN * lift
            x += look.x * gain / lookFlat
            y += gain
            z += look.z * gain / lookFlat
        }
        if (pitchRad < 0f && lookFlat > 0.0) {
            // Pulling up trades speed for height.
            val climb = speedFlat * -Mth.sin(pitchRad.toDouble()) * CLIMB_TRADE
            x -= look.x * climb / lookFlat
            y += climb * CLIMB_LIFT
            z -= look.z * climb / lookFlat
        }
        if (lookFlat > 0.0) {
            x += (look.x / lookFlat * speedFlat - x) * TURN
            z += (look.z / lookFlat * speedFlat - z) * TURN
        }
        return Vec3(x * GLIDE_DRAG_FLAT, y * GLIDE_DRAG_UP, z * GLIDE_DRAG_FLAT)
    }

    /** An attached rocket's push, after the glide's move: toward [look] at a block and a half a tick. */
    fun rocket(
        motion: Vec3,
        look: Vec3,
    ): Vec3 = Vec3(
        motion.x + look.x * ROCKET_KICK + (look.x * ROCKET_SPEED - motion.x) * ROCKET_PULL,
        motion.y + look.y * ROCKET_KICK + (look.y * ROCKET_SPEED - motion.y) * ROCKET_PULL,
        motion.z + look.z * ROCKET_KICK + (look.z * ROCKET_SPEED - motion.z) * ROCKET_PULL,
    )

    /** The velocity after a tick of falling with no glide and no keys held; the move itself uses [motion] as it was. */
    fun fall(
        motion: Vec3,
        gravity: Double,
    ): Vec3 = Vec3(motion.x * AIR_DRAG_FLAT, (motion.y - gravity) * AIR_DRAG_UP, motion.z * AIR_DRAG_FLAT)

    /** `LivingEntity.getEffectiveGravity`: Slow Falling caps it while going down. */
    fun gravity(
        base: Double,
        motionY: Double,
        slowFalling: Boolean,
    ): Double = if (motionY <= 0.0 && slowFalling) minOf(base, SLOW_FALL_GRAVITY) else base

    /** `Entity.checkFallDistanceAccumulation`: a glide that is not dropping fast holds the fall at one block. */
    fun heldFall(
        fall: Double,
        motionY: Double,
    ): Double = if (motionY > HELD_FALL_SPEED && fall > 1.0) 1.0 else fall

    private const val DEGREES = 0.017453292f
    private const val GRAVITY_LIFT = 0.75
    private const val DIVE_GAIN = -0.1
    private const val CLIMB_TRADE = 0.04
    private const val CLIMB_LIFT = 3.2
    private const val TURN = 0.1

    // The game multiplies by these as floats widened to doubles.
    private const val GLIDE_DRAG_FLAT = 0.9900000095367432
    private const val GLIDE_DRAG_UP = 0.9800000190734863
    private const val AIR_DRAG_FLAT = 0.9100000262260437
    private const val AIR_DRAG_UP = 0.9800000190734863

    private const val ROCKET_KICK = 0.1
    private const val ROCKET_SPEED = 1.5
    private const val ROCKET_PULL = 0.5

    private const val SLOW_FALL_GRAVITY = 0.01
    private const val HELD_FALL_SPEED = -0.5
}
