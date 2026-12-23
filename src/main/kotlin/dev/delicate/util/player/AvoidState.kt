package dev.delicate.util.player

import net.minecraft.world.phys.Vec3

/**
 * ElytraAvoid's decisions, once a client tick: whether to flee, wait, fly back to the spot it fled from, or disconnect.
 * Acts only after a while with no movement input; a movement key hands the flight back and forgets the spot. Disconnect
 * also works outside flight.
 */
class AvoidState {
    enum class Phase {
        /** Nobody near, or not allowed to act. */
        IDLE,

        /** Flying away until everyone is past Distance plus [MARGIN]. */
        FLEE,

        /** Everyone is far enough: holding still until nobody has come near for Return Delay. */
        WAIT,

        /** Flying back to the spot. */
        RETURN,
    }

    /** What to do this tick. */
    enum class Act { NONE, FLEE, RETURN, STOP, DISCONNECT }

    /** What happened this tick, for Notify. */
    enum class Event { FLED, RETURNING, ARRIVED, GAVE_UP }

    /** The settings, in ticks and blocks. */
    class Config(
        val distance: Double,
        /** Ticks with no movement input before it may act; 0 acts as soon as the keys are let go. */
        val idleTicks: Int,
        val flyBack: Boolean,
        val returnTicks: Int,
        val disconnect: Boolean,
        val disconnectDistance: Double,
        /** Within this of the spot the return is there. */
        val arrive: Double = ARRIVE,
        /** The return is judged on distance across only, for a glide that holds its own height. */
        val level: Boolean = false,
    )

    /** What the game looks like this tick. */
    class Sight(
        /** A movement key is held. */
        val input: Boolean,
        /** ElytraFly is on, in a mode it can fly (Control, Packet, Grim, Firework, Pitch40), and you are in the air. */
        val flying: Boolean,
        /** SpearGun's Chase is flying a pass, or ArrowAvoid is dodging. */
        val busy: Boolean,
        val position: Vec3,
        /** How far the nearest player to keep away from is, or [Double.POSITIVE_INFINITY]. */
        val nearest: Double,
        /** One of them is within Distance plus [MARGIN] of the spot, waiting there. */
        val spotWatched: Boolean = false,
        /** ElytraFly lets it steer this tick. When it does not, the return is waiting rather than stuck. */
        val steerable: Boolean = true,
        /**
         * The flight is still and can hold where it is. Grim mode only can while a rocket pulls it, so a return that
         * arrives between rockets isn't there yet.
         */
        val settled: Boolean = true,
    )

    var phase = Phase.IDLE
        private set

    /** Where the flight was when the first flee started; kept through every flee and wait until it is back. */
    var spot: Vec3? = null
        private set

    /** Set on the tick something worth a chat line happened; cleared on the next tick. */
    var event: Event? = null
        private set

    private var idle = 0

    /** Ticks in a row with nobody within Distance plus [MARGIN]. */
    private var calm = 0

    /** The way back to the spot. */
    private val homing = ReturnHoming()

    fun reset() {
        phase = Phase.IDLE
        spot = null
        event = null
        idle = 0
        calm = 0
    }

    fun tick(
        config: Config,
        sight: Sight,
    ): Act {
        event = null
        idle = if (sight.input) 0 else (idle + 1).coerceAtMost(Int.MAX_VALUE - 1)
        // The last resort, in any flight or none. With Only When Idle on it also waits out Idle Time, so it never
        // leaves while you are playing.
        if (config.disconnect && sight.nearest <= config.disconnectDistance && idle >= config.idleTicks) return Act.DISCONNECT
        if (sight.input || !sight.flying) {
            forget()
            return Act.NONE
        }
        // Fighting: stand down, but keep the place in the plan for when the fight is over.
        if (sight.busy || idle < config.idleTicks.coerceAtLeast(1)) return Act.NONE

        val near = sight.nearest <= config.distance
        val clear = sight.nearest > config.distance + MARGIN
        when (phase) {
            Phase.IDLE -> if (near) flee(sight)

            Phase.FLEE ->
                if (clear) {
                    phase = Phase.WAIT
                    calm = 0
                }

            Phase.WAIT -> {
                calm = if (clear) calm + 1 else 0
                when {
                    near -> flee(sight)

                    !config.flyBack -> forget()

                    calm >= config.returnTicks && !sight.spotWatched -> {
                        phase = Phase.RETURN
                        homing.start()
                        event = Event.RETURNING
                    }
                }
            }

            Phase.RETURN -> if (near) flee(sight)
        }
        return when (phase) {
            Phase.FLEE -> Act.FLEE
            Phase.RETURN -> homing(config, sight)
            Phase.IDLE, Phase.WAIT -> Act.NONE
        }
    }

    /** The return: on its way, one still move once there, or giving up when it stops getting nearer. */
    private fun homing(
        config: Config,
        sight: Sight,
    ): Act {
        val target = spot ?: return Act.NONE.also { forget() }
        return when (homing.step(target, sight.position, config.arrive, config.level, sight.steerable, sight.settled)) {
            ReturnHoming.Step.ON_WAY -> Act.RETURN

            ReturnHoming.Step.STOP -> Act.STOP

            ReturnHoming.Step.ARRIVED -> {
                forget()
                event = Event.ARRIVED
                Act.STOP
            }

            ReturnHoming.Step.GAVE_UP -> {
                forget()
                event = Event.GAVE_UP
                Act.STOP
            }
        }
    }

    private fun flee(sight: Sight) {
        if (spot == null) spot = sight.position
        // Only a fresh flee from a calm spot is news: one that breaks off a wait or a return is the same chase.
        if (phase == Phase.IDLE) event = Event.FLED
        phase = Phase.FLEE
    }

    private fun forget() {
        phase = Phase.IDLE
        spot = null
        calm = 0
    }

    companion object {
        /** Blocks past Distance everyone must be before the flight stops fleeing. */
        const val MARGIN = 8.0

        /** Within this of the spot a return lent to ElytraFly is there. */
        const val ARRIVE = ReturnHoming.ARRIVE

        /** The return gives up when it has not got this much nearer for [GIVE_UP_TICKS]. */
        const val PROGRESS = ReturnHoming.PROGRESS
        const val GIVE_UP_TICKS = ReturnHoming.GIVE_UP_TICKS
    }
}
