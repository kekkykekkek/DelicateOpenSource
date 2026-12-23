package dev.delicate.util.player

import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/**
 * A way back to a spot, judged once a tick, for ElytraAvoid's and ArrowAvoid's returns: on its way, one still move once
 * there, arrived, or given up when it stops getting nearer.
 */
class ReturnHoming {
    enum class Step {
        /** Still flying back. */
        ON_WAY,

        /** There: one still move this tick. */
        STOP,

        /** Arrived on the tick after the still move. */
        ARRIVED,

        /** It has not got [PROGRESS] nearer for [GIVE_UP_TICKS] ticks it could steer. */
        GAVE_UP,
    }

    /** The nearest approach to the spot so far, and ticks since it last got [PROGRESS] nearer. */
    private var closest = Double.MAX_VALUE
    private var stalled = 0

    /** There: one still move next, so the glide does not coast on past the spot. */
    private var arrived = false

    /** A fresh way back: forgets the closest approach, the stall count and the arrival. */
    fun start() {
        closest = Double.MAX_VALUE
        stalled = 0
        arrived = false
    }

    /**
     * One tick of the way back from [position] to [spot]: there within [arrive] once [settled] (on horizontal distance
     * only when [level]). A tick that is not [steerable] is waiting, not stuck.
     */
    fun step(
        spot: Vec3,
        position: Vec3,
        arrive: Double,
        level: Boolean,
        steerable: Boolean,
        settled: Boolean,
    ): Step {
        if (arrived) {
            arrived = false
            return Step.ARRIVED
        }
        val way = spot.subtract(position)
        val distance = if (level) sqrt(way.x * way.x + way.z * way.z) else way.length()
        if (distance <= arrive && settled) arrived = true
        if (distance < closest - PROGRESS) {
            closest = distance
            stalled = 0
        } else if (steerable && ++stalled > GIVE_UP_TICKS) {
            arrived = false
            return Step.GAVE_UP
        }
        return if (arrived) Step.STOP else Step.ON_WAY
    }

    companion object {
        /** Within this of the spot a return lent to ElytraFly is there. */
        const val ARRIVE = 0.2

        /** The return gives up when it has not got this much nearer for [GIVE_UP_TICKS]. */
        const val PROGRESS = 1.0
        const val GIVE_UP_TICKS = 200
    }
}
