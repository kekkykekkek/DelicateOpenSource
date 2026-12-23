package dev.delicate.util.combat.mace

import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Pose
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Flies an elytra dive ahead in simulation to time a mace smash ([ElytraPhysics]).
 *
 * At every simulated tick it tries swapping to the chestplate and falling free, and looks for the first tick after that
 * when a hit could land with enough fall. From that it answers whether to swap now, how long until the hit, and whether
 * the glide runs into blocks first. The target is assumed to keep its ground speed.
 */
class DivePlanner {
    /** This tick's answer; the same object comes back every tick. */
    class Plan {
        /** Where to look for this tick of the glide. */
        var yaw = 0f
        var pitch = 0f

        /** Swap to the chestplate at this tick's movement packet: free falling from here meets them, and later would not. */
        var swapNow = false

        /** Ticks from now until the first hit could go out, or [NONE]. */
        var hitTicks = NONE

        /** The fall that hit would carry. */
        var fall = 0.0

        /** The glide hits blocks before any swap could land a hit: this dive will not come together from here. */
        var blocked = false

        val found: Boolean get() = hitTicks != NONE
    }

    val plan = Plan()

    private lateinit var player: LocalPlayer
    private lateinit var world: Level
    private var glideBox = AABB(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    private var standBox = glideBox
    private var glideEye = 0.0
    private var standEye = 0.0
    private var targetBox = glideBox
    private var targetX = 0.0
    private var targetZ = 0.0
    private var aimY = 0.0
    private var motionX = 0.0
    private var motionZ = 0.0
    private var lag = 0.0
    private var reach = 0.0

    /** The reach a swap is planned for: a little short of the real one, so a path that only grazes it is not taken. */
    private var planReach = 0.0

    /** Ticks the client keeps gliding after the chestplate goes on, until the server's word that the glide is over gets back. */
    private var glideAfterSwap = 1
    private var gravity = 0.0
    private var slowFalling = false
    private var strikeFall = 0.0

    /**
     * Plans from [player]'s state at the start of a tick for a hit on [target] within [reach]. [boostTicks] is how long
     * the present rocket will still push; [swapLead] is how many ticks after the swap a hit may go; [lagTicks] is how
     * far ahead of this client the server has the target; [glideAfterSwap] is how many ticks this client still glides
     * after the swap.
     */
    fun plan(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
        reach: Double,
        boostTicks: Int,
        swapLead: Int,
        lagTicks: Double,
        glideAfterSwap: Int = 1,
    ): Plan {
        setUp(player, world, target, reach, lagTicks)
        this.glideAfterSwap = glideAfterSwap.coerceAtLeast(1)
        plan.swapNow = false
        plan.hitTicks = NONE
        plan.fall = 0.0
        plan.blocked = false

        var pos = player.position()
        var motion = player.deltaMovement
        var fall = player.fallDistance
        var boost = boostTicks
        var firstSwap = NONE
        var firstHit = NONE
        var laterSwapWorks = false

        for (k in 0 until HORIZON) {
            val (yaw, pitch) = leadAim(pos.add(0.0, glideEye, 0.0).add(motion), motion.length(), k.toDouble())
            if (k == 0) {
                plan.yaw = yaw
                plan.pitch = pitch
            }
            fall = ElytraPhysics.heldFall(fall, motion.y)
            val look = ElytraPhysics.look(yaw, pitch)
            motion = ElytraPhysics.glide(motion, look, pitch, gravityFor(motion.y))
            if (!clear(glideBox, pos, motion)) {
                if (firstSwap == NONE) plan.blocked = true
                break
            }
            pos = pos.add(motion)
            if (motion.y < 0.0) fall -= motion.y
            if (boost > 0) {
                motion = ElytraPhysics.rocket(motion, look)
                boost--
            }

            val hit = if (nearEnough(pos, motion, k)) strikeAfterSwap(pos, motion, fall, k, swapLead, boost) else NONE
            if (hit != NONE) {
                if (firstSwap == NONE) {
                    firstSwap = k
                    firstHit = hit
                    plan.fall = strikeFall
                } else {
                    laterSwapWorks = true
                }
            }
            // Past the first swap that works, only whether waiting one more tick would also work still matters.
            if (firstSwap != NONE && (firstSwap > 0 || k >= 1)) break
        }

        plan.hitTicks = firstHit
        // Wait while waiting still works: the glide keeps steering, a fall does not. Close in, take it.
        plan.swapNow = firstSwap == 0 && (!laterSwapWorks || firstHit <= swapLead + 1)
        return plan
    }

    private fun setUp(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
        reach: Double,
        lagTicks: Double,
    ) {
        this.player = player
        this.world = world
        val glide = player.getDimensions(Pose.FALL_FLYING)
        val stand = player.getDimensions(Pose.STANDING)
        glideBox = glide.makeBoundingBox(0.0, 0.0, 0.0).deflate(SKIN)
        standBox = stand.makeBoundingBox(0.0, 0.0, 0.0).deflate(SKIN)
        glideEye = glide.eyeHeight().toDouble()
        standEye = stand.eyeHeight().toDouble()
        targetBox = target.boundingBox
        targetX = target.x
        targetZ = target.z
        aimY = targetBox.maxY - AIM_DROP
        motionX = target.x - target.xo
        motionZ = target.z - target.zo
        val speed = kotlin.math.sqrt(motionX * motionX + motionZ * motionZ)
        if (speed > MAX_TARGET_SPEED) {
            motionX *= MAX_TARGET_SPEED / speed
            motionZ *= MAX_TARGET_SPEED / speed
        }
        lag = lagTicks
        this.reach = reach
        planReach = (reach - SWAP_MARGIN).coerceAtLeast(MIN_PLAN_REACH)
        gravity = player.gravity
        slowFalling = player.hasEffect(MobEffects.SLOW_FALLING)
    }

    /** From [eye], at [speed], toward where the target will be when we get there: two rounds of guessing the time. */
    private fun leadAim(
        eye: Vec3,
        speed: Double,
        tick: Double,
    ): Pair<Float, Float> {
        var ahead = 0.0
        repeat(LEAD_ROUNDS) {
            val point = aimPoint(tick + ahead)
            ahead = min(eye.distanceTo(point) / max(speed, MIN_LEAD_SPEED), MAX_LEAD_TICKS)
        }
        return RotationUtil.rotationsTo(eye, aimPoint(tick + ahead))
    }

    private fun aimPoint(ticks: Double): Vec3 = Vec3(targetX + motionX * (ticks + lag), aimY, targetZ + motionZ * (ticks + lag))

    /**
     * The chestplate goes on at the end of simulated tick [k], at ([pos], [motion], [fall]), with [boostLeft] ticks of
     * rocket left. This client glides on for [glideAfterSwap] ticks before falling free. A hit at tick X is judged from
     * where tick X-1 left it. Returns the first tick, from now, at which a hit could go out, or [NONE].
     */
    private fun strikeAfterSwap(
        pos: Vec3,
        motion: Vec3,
        fall: Double,
        k: Int,
        swapLead: Int,
        boostLeft: Int,
    ): Int {
        var at = pos
        var velocity = motion
        var fallen = fall
        var boost = boostLeft
        for (g in 1..glideAfterSwap) {
            val (yaw, pitch) = leadAim(at.add(0.0, glideEye, 0.0).add(velocity), velocity.length(), (k + g).toDouble())
            fallen = ElytraPhysics.heldFall(fallen, velocity.y)
            val look = ElytraPhysics.look(yaw, pitch)
            velocity = ElytraPhysics.glide(velocity, look, pitch, gravityFor(velocity.y))
            if (!clear(glideBox, at, velocity)) return NONE
            at = at.add(velocity)
            if (velocity.y < 0.0) fallen -= velocity.y
            if (boost > 0) {
                velocity = ElytraPhysics.rocket(velocity, look)
                boost--
            }
        }
        val first = k + glideAfterSwap + 1
        for (tick in first until first + FALL_WINDOW) {
            if (tick - k >= swapLead && fallen > SMASH_FALL && reaches(at, tick)) {
                strikeFall = fallen
                return tick
            }
            if (!clear(standBox, at, velocity)) return NONE
            at = at.add(velocity)
            if (velocity.y < 0.0) fallen -= velocity.y
            velocity = ElytraPhysics.fall(velocity, gravityFor(velocity.y))
        }
        return NONE
    }

    /** Whether free falling from [pos] could even get to them in time: most ticks of a dive are too far to bother. */
    private fun nearEnough(
        pos: Vec3,
        motion: Vec3,
        k: Int,
    ): Boolean {
        val within = reach + (motion.length() + FALL_SPEED_GAIN) * FALL_WINDOW
        val x = targetX + motionX * (k + lag)
        val z = targetZ + motionZ * (k + lag)
        val dy = (targetBox.minY + targetBox.maxY) / 2 - pos.y
        return (x - pos.x) * (x - pos.x) + dy * dy + (z - pos.z) * (z - pos.z) <= within * within
    }

    /** From the eyes, standing, at feet [pos], to the nearest point of their box [tick] ticks from now. */
    private fun reaches(
        pos: Vec3,
        tick: Int,
    ): Boolean {
        val shift = tick + lag
        val box = targetBox.move(motionX * shift, 0.0, motionZ * shift)
        val eyeY = pos.y + standEye
        val dx = maxOf(box.minX - pos.x, 0.0, pos.x - box.maxX)
        val dy = maxOf(box.minY - eyeY, 0.0, eyeY - box.maxY)
        val dz = maxOf(box.minZ - pos.z, 0.0, pos.z - box.maxZ)
        return dx * dx + dy * dy + dz * dz <= planReach * planReach
    }

    /** Whether [box] at feet [pos] moves by [delta] without touching a block, checked every half block. */
    private fun clear(
        box: AABB,
        pos: Vec3,
        delta: Vec3,
    ): Boolean {
        val steps = max(1, ceil(delta.length() / STEP).toInt())
        for (i in 1..steps) {
            val f = i.toDouble() / steps
            if (!world.noBlockCollision(player, box.move(pos.x + delta.x * f, pos.y + delta.y * f, pos.z + delta.z * f))) return false
        }
        return true
    }

    private fun gravityFor(motionY: Double): Double = ElytraPhysics.gravity(gravity, motionY, slowFalling)

    companion object {
        const val NONE = -1

        /** Ticks of glide flown ahead: a dive from forty blocks takes about twenty. */
        private const val HORIZON = 40

        /** Ticks of free fall tried after each swap. */
        private const val FALL_WINDOW = 8

        /** `MaceItem.canSmashAttack` wants more fall than this. */
        private const val SMASH_FALL = 1.5

        /**
         * How far inside reach a swap's predicted hit must come, as a long, flat dive amplifies small errors in the
         * fall.
         */
        private const val SWAP_MARGIN = 0.5
        private const val MIN_PLAN_REACH = 1.5

        /** Aim a little under the top of their box, so the look ray meets it. */
        private const val AIM_DROP = 0.2

        private const val LEAD_ROUNDS = 2
        private const val MIN_LEAD_SPEED = 0.5
        private const val MAX_LEAD_TICKS = 20.0

        /** A sprint is about 0.28 a tick; anything faster than this is a teleport, not a run. */
        private const val MAX_TARGET_SPEED = 1.0

        /** How much a free fall can speed up over its window, on top of the speed it starts with. */
        private const val FALL_SPEED_GAIN = 0.6

        private const val STEP = 0.5
        private const val SKIN = 1.0e-3
    }
}
