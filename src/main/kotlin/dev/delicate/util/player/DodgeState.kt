package dev.delicate.util.player

import net.minecraft.world.phys.Vec3

/**
 * ArrowAvoid's decisions, once a client tick: wait for Only When Idle, dodge while a projectile is on a hit course or
 * near, then fly a hover back once nothing crosses its spot. A flight you or ElytraAvoid is flying never flies back.
 */
class DodgeState {
    enum class Phase { IDLE, DODGE, WAIT, RETURN }

    enum class Act { NONE, DODGE, RETURN, STOP }

    enum class Event { DODGED, GAVE_UP }

    class Config(
        val idleTicks: Int,
        val flyBack: Boolean,
        /** The flight holds still on its own, so it has a spot to fly back to. */
        val toSpot: Boolean,
        val arrive: Double,
        val returnTicks: Int = RETURN_TICKS,
    )

    class Sight(
        val input: Boolean,
        val flying: Boolean,
        /** SpearGun's Chase is flying a pass. */
        val busy: Boolean,
        val danger: DodgePlanner.Danger,
        val position: Vec3,
        /** ElytraAvoid is fleeing, waiting or flying back. */
        val othersActive: Boolean = false,
        /** A watched path still crosses the spot. */
        val spotThreatened: Boolean = false,
        val steerable: Boolean = true,
        val settled: Boolean = true,
    )

    var phase = Phase.IDLE
        private set
    var spot: Vec3? = null
        private set
    var event: Event? = null
        private set

    val dodging: Boolean get() = phase == Phase.DODGE

    private var idle = 0
    private var calm = 0

    /** You flew it yourself during this dodge: no spot, no wait, no way back. */
    private var manual = false
    private val homing = ReturnHoming()

    fun reset() {
        forget()
        event = null
        idle = 0
    }

    fun tick(
        config: Config,
        sight: Sight,
    ): Act {
        event = null
        idle = if (sight.input) 0 else (idle + 1).coerceAtMost(Int.MAX_VALUE - 1)
        if (!sight.flying) return Act.NONE.also { forget() }
        if (sight.input) {
            if (config.idleTicks > 0) return Act.NONE.also { forget() }
            manual = true
            spot = null
        }
        if (sight.busy || idle < config.idleTicks) return Act.NONE
        val danger = sight.danger
        when (phase) {
            Phase.IDLE ->
                if (danger == DodgePlanner.Danger.HIT) {
                    phase = Phase.DODGE
                    event = Event.DODGED
                    spot = if (manual || sight.othersActive || !config.toSpot) null else sight.position
                }

            Phase.DODGE ->
                if (danger == DodgePlanner.Danger.CLEAR) {
                    if (spot != null && config.flyBack && !sight.othersActive && !manual) {
                        phase = Phase.WAIT
                        calm = 0
                    } else {
                        forget()
                    }
                }

            Phase.WAIT ->
                when {
                    danger == DodgePlanner.Danger.HIT -> phase = Phase.DODGE

                    sight.othersActive || manual -> forget()

                    danger == DodgePlanner.Danger.NEAR || sight.spotThreatened -> calm = 0

                    ++calm >= config.returnTicks -> {
                        phase = Phase.RETURN
                        homing.start()
                    }
                }

            Phase.RETURN ->
                when {
                    danger == DodgePlanner.Danger.HIT -> phase = Phase.DODGE
                    sight.othersActive || manual -> forget()
                }
        }
        if (phase == Phase.IDLE) manual = false
        return when (phase) {
            Phase.DODGE -> Act.DODGE
            Phase.RETURN -> home(config, sight)
            Phase.IDLE, Phase.WAIT -> Act.NONE
        }
    }

    private fun home(
        config: Config,
        sight: Sight,
    ): Act {
        val target = spot ?: return Act.NONE.also { forget() }
        return when (homing.step(target, sight.position, config.arrive, false, sight.steerable, sight.settled)) {
            ReturnHoming.Step.ON_WAY -> Act.RETURN

            ReturnHoming.Step.STOP -> Act.STOP

            ReturnHoming.Step.ARRIVED -> Act.STOP.also { forget() }

            ReturnHoming.Step.GAVE_UP -> {
                forget()
                event = Event.GAVE_UP
                Act.STOP
            }
        }
    }

    private fun forget() {
        phase = Phase.IDLE
        spot = null
        calm = 0
        manual = false
    }

    companion object {
        /** Ticks with the course clear, and nothing crossing the spot, before a hover flies back. */
        const val RETURN_TICKS = 10

        /** What the flight does a tick if ArrowAvoid does nothing: still only for a hover that nobody else is flying. */
        fun rest(
            holdsStill: Boolean,
            keysHeld: Boolean,
            othersActive: Boolean,
            phase: Phase,
            ours: Vec3,
        ): Vec3 = if (holdsStill && !keysHeld && !othersActive && phase != Phase.RETURN) Vec3.ZERO else ours
    }
}
