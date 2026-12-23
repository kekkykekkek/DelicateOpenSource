package dev.delicate.util.player

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.util.BaritoneBridge
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.SectionPos
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.util.Mth
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.phys.AABB
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class ElytraBounce(
    private val owner: Any,
    private val pitch: () -> Float,
    private val snapHeading: () -> Boolean,
    private val followBaritone: () -> Boolean,
    private val holdLanding: () -> Boolean,
    private val maxSpeed: () -> Float,
    private val avoidObstacles: () -> Boolean,
) {
    private val mc
        get() = Minecraft.getInstance()

    /** Driving keys and rotation this tick. */
    private var engaged = false
    private var submitted = false
    private var braking = false

    private var heading = Float.NaN
    private var groundY = Double.NaN
    private var wasGrounded = false

    private var pauseTicks = 0
    private var setbackWindowStart = 0L
    private var setbacksInWindow = 0

    /** Set from the netty thread; handled at the next movement tick. */
    @Volatile
    private var setbackPending = false

    private val held = ArrayDeque<Packet<*>>()
    private var holding = false
    private var holdTicks = 0
    private var releasing = false

    private val route = BaritoneRoute()
    private val planner = BouncePlanner()

    /** Jump with the sprint boost; off, the hop coasts and bleeds speed for a turn. */
    private var boost = true
    private var brakeTicks = 0
    private var pausedOutside = false
    private var warnedNoBaritone = false

    /** Where the bounce last handed Baritone the controls; it takes them back only once Baritone has moved on. */
    private var handoffX = Double.NaN
    private var handoffZ = Double.NaN

    /** Our own jump output last tick; Baritone swapping the input object resets vanilla's. */
    private var lastJump = false

    /** `sendPosition` head: plan the next tick, and hold the landing packet if this is one. */
    fun onPreMovement(player: LocalPlayer) {
        if (setbackPending) {
            setbackPending = false
            if (engaged) onSetback(player)
        }
        if (pauseTicks > 0) pauseTicks--

        val grounded = player.onGround()

        if (!canBounce(player)) {
            stop()
            wasGrounded = grounded
            return
        }

        if (grounded || groundY.isNaN()) groundY = player.y

        if (followBaritone()) {
            if (!followRoute(player, grounded)) {
                stop()
                wasGrounded = grounded
                return
            }
        } else {
            route.release()
            boost = true
            heading = nextHeading(viewYaw(player))

            val hazard = avoidObstacles() && hazardAhead(player, heading, stoppingRoom(player, braking))
            if (hazard && !braking) player.displayClientMessage(Component.literal("ElytraFly: obstacle ahead, stopping"), true)
            braking = hazard
        }
        engaged = true

        // Pitch shapes the hop; silent unless physics would ignore a silent rotation. A planned turn is flown as planned.
        RotationManager.submit(
            owner,
            heading,
            pitch(),
            ROTATION_PRIORITY,
            speed = if (followBaritone()) RotationManager.INSTANT_SPEED else RotationManager.INSTANT_SPEED - 10f,
            silent = RotationManager.moveFix != RotationManager.MoveFix.OFF,
            restore = true,
        )
        submitted = true

        // Next tick jumps; sending both packets together means the server never ticks us grounded.
        if (grounded && !wasGrounded && player.isFallFlying && !braking && holdLanding()) {
            holding = true
            holdTicks = 0
        }

        wasGrounded = grounded
    }

    fun onInput(
        event: MovementInputEvent,
        player: LocalPlayer,
    ) {
        if (!engaged) {
            lastJump = false
            return
        }

        event.sneak = false

        if (braking) {
            event.forward = 0f
            event.sideways = 0f
            event.jump = false
            event.sprint = false
        } else {
            steerForward(event, player)
            event.sprint = true

            val grounded = player.onGround()
            event.jump =
                when {
                    grounded -> true
                    player.isFallFlying -> false
                    else -> !(event.wasJumping || lastJump)
                }

            if (grounded && boost) {
                setSprint(event, player)
            } else if (grounded) {
                event.sprint = false
                player.isSprinting = false
            }
        }

        lastJump = event.jump
        if (followBaritone()) route.guard(player, event.sprint)
    }

    fun onPacketSend(event: PacketSendEvent) {
        // Netty-thread sends (keep-alive) pass; order only matters for the main thread's.
        if (!holding || releasing || !mc.isSameThread) return

        event.cancelled = true
        held.addLast(event.packet)

        if (held.size >= MAX_HELD) release()
    }

    fun onPositionCorrection() {
        setbackPending = true
    }

    /** End of tick: the hold spans the landing tick and the jump tick after it. */
    fun onTickEnd() {
        if (!holding) return
        if (++holdTicks >= HOLD_TICKS) release()
    }

    /** Stops driving and sends anything held. */
    fun stop() {
        engaged = false
        braking = false
        boost = true
        brakeTicks = 0
        pausedOutside = false
        heading = Float.NaN

        if (submitted) {
            submitted = false
            RotationManager.withdraw(owner)
        }

        route.release()
        release()
    }

    /** Drops held packets without sending them; for world changes. */
    fun discard() {
        route.release()
        engaged = false
        braking = false
        brakeTicks = 0
        pausedOutside = false
        lastJump = false
        handoffX = Double.NaN
        handoffZ = Double.NaN
        submitted = false
        heading = Float.NaN
        groundY = Double.NaN
        wasGrounded = false
        pauseTicks = 0
        setbacksInWindow = 0
        setbackPending = false
        holding = false
        holdTicks = 0
        held.clear()
    }

    private fun onSetback(player: LocalPlayer) {
        release()

        val now = System.currentTimeMillis()
        if (now - setbackWindowStart > SETBACK_WINDOW_MS) {
            setbackWindowStart = now
            setbacksInWindow = 0
        }
        setbacksInWindow++

        if (setbacksInWindow >= SETBACK_LIMIT) {
            setbacksInWindow = 0
            pauseTicks = LONG_PAUSE_TICKS
            player.displayClientMessage(Component.literal("ElytraFly: repeated setbacks, this server may block bouncing"), true)
        } else {
            pauseTicks = SETBACK_PAUSE_TICKS
            player.displayClientMessage(Component.literal("ElytraFly: set back, pausing bounce"), true)
        }
    }

    private fun release() {
        holding = false
        holdTicks = 0
        if (held.isEmpty()) return

        val network = mc.connection
        if (network == null) {
            held.clear()
            return
        }

        releasing = true
        try {
            while (held.isNotEmpty()) network.send(held.removeFirst())
        } finally {
            releasing = false
        }
    }

    private fun canBounce(player: LocalPlayer): Boolean {
        if (pauseTicks > 0) return false
        if (!ElytraHelper.isWearing(player)) return false
        if (player.abilities.flying || player.isPassenger) return false
        if (player.isInWater || player.isInLava || player.onClimbable()) return false
        if (player.hasEffect(MobEffects.LEVITATION)) return false

        // Sneak is the brake.
        return !mc.options.keyShift.isDown
    }

    /** The move fix turns camera-frame input onto the physics yaw; pre-rotate so the result is forward. */
    private fun steerForward(
        event: MovementInputEvent,
        player: LocalPlayer,
    ) {
        if (RotationManager.moveFix == RotationManager.MoveFix.SILENT && RotationManager.correctingPhysics) {
            val delta = Math.toRadians((RotationManager.cameraYaw(player) - player.yRot).toDouble())
            event.sideways = sin(delta).toFloat()
            event.forward = cos(delta).toFloat()
        } else {
            event.sideways = 0f
            event.forward = 1f
        }
    }

    /** The jump's 0.2 b/t needs sprint, and vanilla cannot restart sprint mid-glide. */
    private fun setSprint(
        event: MovementInputEvent,
        player: LocalPlayer,
    ) {
        val limit = maxSpeed()
        if (limit > 0f && horizontalSpeed(player) >= limit) {
            event.sprint = false
            player.isSprinting = false
            return
        }

        if (!player.isSprinting && canSprint(player)) player.isSprinting = true
    }

    private fun canSprint(player: LocalPlayer): Boolean {
        // Grim SprintA.
        if (player.foodData.foodLevel <= SPRINT_FOOD && !player.abilities.mayfly) return false
        if (player.isUsingItem || player.horizontalCollision) return false
        return !player.hasEffect(MobEffects.BLINDNESS)
    }

    /** Where the player looks, even while a rotation holds the head or the packet. */
    private fun viewYaw(player: LocalPlayer): Float = if (RotationManager.hijackingLook) {
        RotationManager.intendedYaw
    } else {
        RotationManager.cameraYaw(player)
    }

    /** Snap holds the nearest 45° line until you look well past it. */
    private fun nextHeading(view: Float): Float {
        if (!snapHeading()) return view

        val current = heading
        if (!current.isNaN() && abs(Mth.wrapDegrees(view - current)) <= SNAP_HOLD) return current

        return (view / SNAP_ANGLE).roundToInt() * SNAP_ANGLE
    }

    /**
     * Bounces along Baritone's path. False means Baritone walks this tick. Taking over pauses Baritone; it still runs
     * on landings, to follow and plan ahead.
     */
    private fun followRoute(
        player: LocalPlayer,
        grounded: Boolean,
    ): Boolean {
        if (!BaritoneBridge.isAvailable) {
            if (!warnedNoBaritone) {
                warnedNoBaritone = true
                player.displayClientMessage(Component.literal("ElytraFly: Baritone heading needs Baritone installed"), true)
            }
            return false
        }

        val course = route.course(player)

        if (!engaged) {
            // Take over from a walking Baritone, on the ground, with room to get up to speed.
            if (course == null || !grounded || !BaritoneBridge.isPathing()) return false
            if (!handoffX.isNaN() && Mth.length(player.x - handoffX, player.z - handoffZ) < RESUME_GAP) return false
            val plan = plan(player, course) ?: return false
            if (plan.action != BouncePlanner.Action.DRIVE || plan.ahead < ENGAGE_LENGTH || !route.hold(pause = true)) return false

            heading = plan.yaw
            braking = false
            boost = true
            brakeTicks = 0
            return true
        }

        // `#pause` shows only on the ticks Baritone runs; it holds until the bounce has stopped.
        if (BaritoneBridge.pausedByOther()) pausedOutside = true

        val plan = if (course != null && !pausedOutside) plan(player, course) else null
        // A brake begun on the ground runs to a stop; hopping off again a tick late only stutters.
        val action = if (braking && grounded) BouncePlanner.Action.BRAKE else plan?.action ?: BouncePlanner.Action.BRAKE
        if (plan != null) heading = plan.yaw

        braking = action == BouncePlanner.Action.BRAKE
        boost = action == BouncePlanner.Action.DRIVE
        if (braking) {
            val stopped = grounded && !player.isFallFlying && horizontalSpeed(player) < HANDOFF_SPEED
            if (stopped || ++brakeTicks > BRAKE_TIMEOUT_TICKS) {
                handoffX = player.x
                handoffZ = player.z
                // Baritone saw little of the bounce; it plans afresh from here rather than walking back to its last fix.
                route.release()
                BaritoneBridge.repathGoal()
                return false
            }
        } else {
            brakeTicks = 0
        }

        // Baritone runs to plan a path, or while gliding on one; a landing that would cancel its path waits.
        val landed = !braking && grounded && player.isFallFlying && course != null
        val sync = landed && (course.syncSafe || course.lagging || course.remaining < REPLAN_DISTANCE)
        return route.hold(pause = route.live && !sync)
    }

    private fun plan(
        player: LocalPlayer,
        course: BounceCourse,
    ): BouncePlanner.Plan? {
        val level = mc.level ?: return null
        val velocity = player.deltaMovement
        val latency = mc.connection?.getPlayerInfo(player.uuid)?.latency ?: 0
        val limit = maxSpeed()
        val boostBelow =
            when {
                !canSprint(player) -> -1.0
                limit > 0f -> limit.toDouble()
                else -> Double.MAX_VALUE
            }
        return planner.plan(
            level,
            course,
            player.x,
            player.y,
            player.z,
            velocity.x,
            velocity.y,
            velocity.z,
            player.onGround(),
            player.isFallFlying,
            groundY,
            pitch(),
            boostBelow,
            1 + latency / 50,
        )
    }

    /** Distance to stop from this speed; [resuming] asks instead for room to get back up to speed. */
    private fun stoppingRoom(
        player: LocalPlayer,
        resuming: Boolean,
    ): Double {
        val latency = mc.connection?.getPlayerInfo(player.uuid)?.latency ?: 0
        val stopTicks = HOP_TICKS + latency / 50 + SKID_TICKS

        val speed = if (resuming) max(horizontalSpeed(player), RESUME_SPEED) else horizontalSpeed(player)
        return (speed * stopTicks + SCAN_MARGIN).coerceAtMost(SCAN_MAX)
    }

    private fun hazardAhead(
        player: LocalPlayer,
        heading: Float,
        distance: Double,
    ): Boolean {
        val level = mc.level ?: return false

        val yaw = Math.toRadians(heading.toDouble())
        val dx = -sin(yaw)
        val dz = cos(yaw)
        val ground = groundY

        var d = SCAN_STEP
        while (d <= distance) {
            val x = player.x + dx * d
            val z = player.z + dz * d

            if (!level.chunkSource.hasChunk(SectionPos.posToSectionCoord(x), SectionPos.posToSectionCoord(z))) return true

            val body = AABB(x - HALF_WIDTH, ground + STEP_HEIGHT, z - HALF_WIDTH, x + HALF_WIDTH, ground + HOP_HEIGHT, z + HALF_WIDTH)
            if (!level.noBlockCollision(player, body)) return true

            val support = AABB(x - HALF_WIDTH, ground - 1.0, z - HALF_WIDTH, x + HALF_WIDTH, ground - SUPPORT_GAP, z + HALF_WIDTH)
            if (level.noBlockCollision(player, support)) return true

            if (BouncePlanner.dangerIn(level, x, z, ground - SUPPORT_GAP, ground + HOP_HEIGHT)) return true

            d += SCAN_STEP
        }

        return false
    }

    private fun horizontalSpeed(player: LocalPlayer): Double {
        val velocity = player.deltaMovement
        return sqrt(velocity.x * velocity.x + velocity.z * velocity.z)
    }

    private companion object {
        /** Below NoFall's, above combat aim. */
        const val ROTATION_PRIORITY = 50

        /** Landing tick plus the jump tick. */
        const val HOLD_TICKS = 2
        const val MAX_HELD = 64

        const val SETBACK_PAUSE_TICKS = 10
        const val LONG_PAUSE_TICKS = 100
        const val SETBACK_LIMIT = 3
        const val SETBACK_WINDOW_MS = 10_000L

        const val SPRINT_FOOD = 6

        const val SNAP_ANGLE = 45f
        const val SNAP_HOLD = 27.5f

        /** Ticks in a hop, and to skid to a stop once the glider closes. */
        const val HOP_TICKS = 12
        const val SKID_TICKS = 3

        const val SCAN_STEP = 0.3
        const val SCAN_MARGIN = 3.0
        const val SCAN_MAX = 80.0
        const val RESUME_SPEED = 1.5

        /** Below this, with the glider closed, Baritone walks on from where the bounce stopped. */
        const val HANDOFF_SPEED = 0.1
        const val BRAKE_TIMEOUT_TICKS = 60

        /** Blocks Baritone must walk from a handoff before the bounce takes over again. */
        const val RESUME_GAP = 4.0

        /** Course ahead needed to take over from a walking Baritone. */
        const val ENGAGE_LENGTH = 24.0

        /** Planned path left below which a landing may cost Baritone its path, to have it plan from here. */
        const val REPLAN_DISTANCE = 96.0

        /** Half the glider's width; steps below vanilla's 0.6 step height are climbed. */
        const val HALF_WIDTH = 0.3
        const val STEP_HEIGHT = 0.6

        /** Jump apex plus the gliding box. */
        const val HOP_HEIGHT = 1.9
        const val SUPPORT_GAP = 0.05
    }
}
