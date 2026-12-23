package dev.delicate.util.player

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.movement.ElytraFly
import net.minecraft.client.Options
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Flies ElytraFly for another module (ElytraAvoid, ArrowAvoid). Control and Packet are lent the move (ElytraFly.steer);
 * Grim, Firework and Pitch40 fly where you look, so it turns the view, and in Grim holds forward, jump and sneak. Can
 * restore the view afterwards.
 */
class ElytraDrive {
    /** How a flight is flown: the moves ElytraFly lends other modules, or the view the mode follows. */
    enum class Drive { LENT, VIEW }

    /** The way back's heading along whatever stands between us and the spot, kept until the spot is in sight again. */
    private var detour: Vec3? = null

    /** The view to turn to at the end of this tick, in the modes that fly where you look; null leaves it alone. */
    private var aimYaw: Float? = null
    private var aimPitch: Float? = null

    /** The view to turn back to once the module is done: a glide flies on the way it was going. */
    private var startYaw: Float? = null
    private var startPitch = 0f

    /** The view is turning back to the remembered one. */
    var restoring = false
        private set

    /** Grim mode moves only on input: forward, and jump or sneak to climb or dive, given at this tick's input. */
    private var pushForward = false
    private var pushUp = false
    private var pushDown = false

    /** This tick's lent move, for [reissue]. */
    private var lent: Vec3? = null

    fun reset() {
        detour = null
        aimYaw = null
        aimPitch = null
        startYaw = null
        restoring = false
        pushForward = false
        lent = null
    }

    /** A fresh flee or return: no detour from the last way back, and the view no longer turning back. */
    fun fresh() {
        detour = null
        restoring = false
    }

    fun drive(fly: ElytraFly?): Drive? = if (fly == null || !fly.enabled) null else driveOf(fly.mode.current)

    /**
     * The speeds (across, up and down; blocks a tick) [fly] can be flown at, or null when it cannot be steered now.
     * Firework and Pitch40 hold their own height and go as fast as the glide does.
     */
    fun limits(
        player: LocalPlayer,
        fly: ElytraFly,
        drive: Drive,
    ): Pair<Double, Double>? {
        if (drive == Drive.LENT) return fly.steerLimits(player)
        if (!player.isFallFlying && !fly.chestFlying(player)) return null
        if (fly.mode.current == MODE_GRIM) return fly.speed.value.toDouble() to fly.verticalSpeed.value.toDouble()
        val motion = player.deltaMovement
        return max(sqrt(motion.x * motion.x + motion.z * motion.z), MIN_GLIDE) to 0.0
    }

    /** The heights [fly]'s flight keeps between: [minHeight] and [maxHeight], short of each by what its climbs and dives carry past. */
    fun band(
        player: LocalPlayer,
        fly: ElytraFly,
        minHeight: Double,
        maxHeight: Double,
    ): Pair<Double, Double> = FleeHeights.band(minHeight, (player.level().minY + FLOOR_ROOM).toDouble(), maxHeight, heightMargin(fly.mode.current))

    /** Grim mode with Hover on: it can stop and hold still, but only while a rocket pulls it. */
    fun holds(
        fly: ElytraFly?,
        drive: Drive?,
    ): Boolean = drive == Drive.VIEW && fly != null && fly.mode.current == MODE_GRIM && fly.hover.value

    /**
     * [move] made safe by [clearance] over [ahead] blocks. A glide that climbs and dives by itself (Firework, Pitch40)
     * is checked along its own slope, and only its heading may change.
     */
    fun clear(
        player: LocalPlayer,
        fly: ElytraFly,
        drive: Drive,
        clearance: FlightClearance,
        move: Vec3,
        horizontal: Double,
        vertical: Double,
        ahead: Double,
    ): Vec3 {
        if (drive != Drive.VIEW || fly.mode.current == MODE_GRIM) return clearance.steer(player, move, horizontal, vertical, ahead)
        val flat = sqrt(move.x * move.x + move.z * move.z)
        if (flat < MIN_FLAT) return move
        val motion = player.deltaMovement
        val across = max(sqrt(motion.x * motion.x + motion.z * motion.z), MIN_PATH_ACROSS)
        val path = Vec3(move.x / flat * across, motion.y, move.z / flat * across)
        return clearance.steer(player, path, horizontal, vertical, ahead, tilt = false)
    }

    /**
     * Whether the chunks a step past where ElytraFly's Chunk Guard looks along [move] have loaded, as past their edge
     * the flight would stop dead. [steers]: ElytraFly steers the flight (Control, Packet).
     */
    fun loaded(
        player: LocalPlayer,
        move: Vec3,
        horizontal: Double,
        steers: Boolean,
    ): Boolean {
        val flat = sqrt(move.x * move.x + move.z * move.z)
        if (flat < MIN_FLAT) return true
        val reach = ChunkGuard.reach(horizontal, steers) + ChunkGuard.STEP
        return ChunkGuard.loaded(player.level(), player.x, player.z, move.x / flat, move.z / flat, reach)
    }

    /** One tick of the way back to [spot], kept inside [band]; a Grim hover lets go once there and ElytraFly holds it. */
    fun home(
        player: LocalPlayer,
        fly: ElytraFly,
        drive: Drive,
        clearance: FlightClearance,
        spot: Vec3,
        limits: Pair<Double, Double>,
        band: Pair<Double, Double>,
    ) {
        val (horizontal, vertical) = limits
        val from = player.position()
        // A glide that holds its own height heads for the spot across only; the rest keeps between Min and Max Height.
        val (bottom, top) = band
        val target = if (vertical > 0.0) Vec3(spot.x, spot.y.coerceIn(bottom, top), spot.z) else Vec3(spot.x, from.y, spot.z)
        val direct = FleePlanner.toward(from, target, horizontal, vertical)
        // With the spot behind a wall, steering straight at it would flip back and forth along the wall, so keep to the
        // way round until it is in sight again.
        val middle = Vec3(0.0, player.bbHeight / 2.0, 0.0)
        val inSight = FlightClearance.lineClear(player, from.add(middle), target.add(middle))
        val wanted = detour?.takeIf { !inSight }?.let { Vec3(it.x, (target.y - from.y).coerceIn(-vertical, vertical), it.z) } ?: direct
        val move = clear(player, fly, drive, clearance, wanted, horizontal, vertical, from.distanceTo(target) + RETURN_SPARE)
        detour = move.takeIf { !inSight && (clearance.turned || detour != null) && it.horizontalDistanceSqr() > MIN_FLAT * MIN_FLAT }
        // Grim mode at the spot: let go, and ElytraFly's hover stops the glide while a rocket pulls it.
        if (holds(fly, drive) && from.distanceTo(target) <= GRIM_ARRIVE) return
        fly(fly, drive, move, vertical)
    }

    /** At the start of a tick: no view to turn, no keys to hold and no move lent yet. */
    fun beginTick() {
        aimYaw = null
        aimPitch = null
        pushForward = false
        lent = null
    }

    /**
     * Flies [move] this tick: lent to ElytraFly in Control and Packet, or as the view to turn to in the other modes,
     * Grim with forward held and jump or sneak for a climb or dive.
     */
    fun fly(
        fly: ElytraFly,
        drive: Drive,
        move: Vec3,
        vertical: Double,
    ) {
        if (drive == Drive.LENT) {
            fly.steer(move)
            lent = move
            return
        }
        val (yaw, pitch) = aim(move) ?: return
        aimYaw = yaw
        if (fly.mode.current != MODE_GRIM) return
        aimPitch = pitch
        pushForward = true
        val (up, down) = climbKeys(move, vertical)
        pushUp = up
        pushDown = down
    }

    /** Lends this tick's move again, so it is the last one ElytraFly hears before its glide step. */
    fun reissue(fly: ElytraFly) {
        lent?.let { fly.steer(it) }
    }

    /** Grim mode's keys for this tick, written into the input ElytraFly reads. */
    fun onInput(event: MovementInputEvent) {
        if (!pushForward) return
        event.forward = 1f
        event.sideways = 0f
        event.jump = pushUp
        event.sneak = pushDown
    }

    /** Turns the view toward this tick's aim, or back to where it was before, a step at a time. */
    fun turnView(player: LocalPlayer) {
        val yaw = aimYaw ?: startYaw?.takeIf { restoring } ?: return
        val pitch = aimPitch ?: startPitch.takeIf { restoring && aimYaw == null && grim() }
        player.yRot = player.yRot + Mth.wrapDegrees(yaw - player.yRot).coerceIn(-YAW_STEP, YAW_STEP)
        if (pitch != null) player.xRot = (player.xRot + (pitch - player.xRot).coerceIn(-PITCH_STEP, PITCH_STEP)).coerceIn(-90f, 90f)
        val there = abs(Mth.wrapDegrees(yaw - player.yRot)) < SETTLED && (pitch == null || abs(pitch - player.xRot) < SETTLED)
        if (aimYaw == null && there) {
            restoring = false
            startYaw = null
        }
    }

    /** The view to turn back to once the module is done. */
    fun remember(
        yaw: Float,
        pitch: Float,
    ) {
        startYaw = yaw
        startPitch = pitch
    }

    /** Turns the view back to the remembered one, if there is one. */
    fun restore() {
        restoring = startYaw != null
    }

    /** Your keys took the flight over, view and all: nothing to put back. */
    fun forgetView() {
        startYaw = null
        restoring = false
    }

    private fun grim(): Boolean = ModuleManager.get<ElytraFly>()?.mode?.current == MODE_GRIM

    companion object {
        /** The ElytraFly modes that let another module fly the glide (ElytraFly.steer). */
        val LENT_MODES = setOf("Control", "Packet")

        /** The ElytraFly modes that fly where you look; Bounce follows its own heading along the ground and is left alone. */
        val VIEW_MODES = setOf("Grim", "Firework", "Pitch40")
        const val MODE_GRIM = "Grim"

        /** How far inside Max and Min Height each ElytraFly mode turns: what its climbs and dives carry on past. */
        private val HEIGHT_MARGINS = mapOf("Control" to 1.0, "Packet" to 1.0, "Grim" to 4.0, "Firework" to 4.0, "Pitch40" to 12.0)
        private const val HEIGHT_MARGIN = 4.0

        /** A flight keeps this far over the bottom of the world. */
        private const val FLOOR_ROOM = 16

        /**
         * How near the spot a return counts as there: Grim hovers close by once slower than [STILL] blocks a tick; a
         * glide that cannot stop passes within this.
         */
        const val GRIM_ARRIVE = 1.5
        const val STILL = 0.1
        const val GLIDE_ARRIVE = 8.0

        /** A glide's speed across is taken as at least this, blocks a tick; its path, checked, as at least the other. */
        const val MIN_GLIDE = 1.0
        private const val MIN_PATH_ACROSS = 0.1

        /** The return looks this many blocks past the spot for blocks and water. */
        private const val RETURN_SPARE = 6.0

        /** Degrees a tick the view turns at most, across and up or down. */
        private const val YAW_STEP = 45f
        private const val PITCH_STEP = 30f
        private const val SETTLED = 0.5f

        /** Grim mode climbs or dives (jump or sneak) when the move does so at more than this share of Vertical Speed. */
        private const val RISE_SHARE = 0.3

        const val MIN_FLAT = 1.0e-3

        fun driveOf(mode: String): Drive? = when (mode) {
            in LENT_MODES -> Drive.LENT
            in VIEW_MODES -> Drive.VIEW
            else -> null
        }

        fun heightMargin(mode: String): Double = HEIGHT_MARGINS[mode] ?: HEIGHT_MARGIN

        /** The view (yaw, pitch) that flies [move]; null when it does not go across. */
        fun aim(move: Vec3): Pair<Float, Float>? {
            val flat = sqrt(move.x * move.x + move.z * move.z)
            if (flat < MIN_FLAT) return null
            return Math.toDegrees(atan2(-move.x, move.z)).toFloat() to (-Math.toDegrees(atan2(move.y, flat))).toFloat()
        }

        /** Grim mode's (jump, sneak) for [move]: a climb or a dive at more than [RISE_SHARE] of [vertical]. */
        fun climbKeys(
            move: Vec3,
            vertical: Double,
        ): Pair<Boolean, Boolean> = (move.y > vertical * RISE_SHARE) to (move.y < -vertical * RISE_SHARE)

        /** A movement key is held: the flight is yours. */
        fun keysHeld(options: Options): Boolean = options.keyUp.isDown || options.keyDown.isDown || options.keyLeft.isDown ||
            options.keyRight.isDown || options.keyJump.isDown || options.keyShift.isDown
    }
}
