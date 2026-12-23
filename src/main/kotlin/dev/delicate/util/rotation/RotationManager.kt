package dev.delicate.util.rotation

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.PacketLedger
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec2
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt

object RotationManager : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    class Request(
        val owner: Any,
        var yaw: Float,
        var pitch: Float,
        var priority: Int,
        var speed: Float,
        var submittedTick: Long,
        var silent: Boolean,
        var restore: Boolean,
    )

    private const val REQUEST_EXPIRY_TICKS = 2L

    /**
     * A server teleport's rotation is checked against the silent ones sent in the last [ECHO_TICKS] ticks, at most
     * [ECHO_HISTORY] of them; this close counts as the same.
     */
    private const val ECHO_TICKS = 20L
    private const val ECHO_HISTORY = 20
    private const val ECHO_EPSILON = 0.01f

    private const val REACHED_EPSILON = 0.05f

    /** A turn this close to the last placement's counts as a repeat, wider than Grim's 0.0001 to be safe. */
    private const val AVOID_TURN_MARGIN = 0.001f

    /** The least a repeated turn is changed by when mouse steps are off; well past [AVOID_TURN_MARGIN]. */
    private const val MIN_TURN_CHANGE = 0.01f

    /** A request asking for this much or more is asking to be there now, so the curve is skipped. */
    const val INSTANT_SPEED = 180f

    private val requests = LinkedHashMap<Any, Request>()

    private var active: Request? = null

    private var tickCounter = 0L
    private var heldSinceTick = 0L

    var silent = true

    var quantize = true

    /** Ease-out: share of the remaining arc covered per tick. 0 stops dead on the target. */
    var smoothing = 0.55f

    var acceleration = 0.3f

    var restoreSpeed = 45f

    enum class MoveFix { OFF, SILENT, STRICT }

    var moveFix = MoveFix.SILENT

    /** Draws your own model with the server's rotation while a silent aim holds it. */
    var showRotation = true

    fun restoreDefaults() {
        showRotation = true
        silent = true
        quantize = true
        smoothing = 0.55f
        acceleration = 0.3f
        restoreSpeed = 45f
        moveFix = MoveFix.SILENT
    }

    /** Guards against resolving twice in one movement tick. */
    private var resolvedForTick = Int.MIN_VALUE
    private var resolvedPlayer: LocalPlayer? = null

    /** The rotation being driven. Yaw is unbounded and continuous with the player's own. */
    var yaw = 0f
        private set

    var pitch = 0f
        private set

    /** Where the player means to look while a visible hijack holds the head. */
    var intendedYaw = 0f
        private set

    var intendedPitch = 0f
        private set

    /** The rotation carried by the last movement packet that had one. */
    var serverYaw = 0f
        private set

    var serverPitch = 0f
        private set

    /** The rotation the movement packet with one before that carried. */
    private var priorYaw = 0f
    private var priorPitch = 0f

    private var serverKnown = false

    /** Steering toward a target or easing back from one; stays true through the release glide. */
    private var engaged = false

    /** Whether the current engagement is packet-only, or moves the head itself. */
    private var silentMode = true

    val spoofing: Boolean get() = engaged && silentMode

    val hijackingLook: Boolean get() = active?.silent == false

    /** Last value written to the player while hijacking, so mouse movement can be told apart. */
    private var appliedYaw = Float.NaN
    private var appliedPitch = Float.NaN
    private var pendingRestore = false

    private var settledTicks = 0

    /** Degrees covered last tick; the ease-in is expressed relative to it. */
    private var lastStep = 0f

    /** Last tick's target, so a moving one can be fed forward. NaN between turns. */
    private var lastTargetYaw = Float.NaN
    private var lastTargetPitch = Float.NaN

    /** The camera rotation held aside while the server rotation is on the player. */
    private var heldYaw = 0f
    private var heldPitch = 0f
    private var holdingClient = false

    /** [speed] defaults just under [INSTANT_SPEED] so unconsidered callers still get easing. */
    fun submit(
        owner: Any,
        yaw: Float,
        pitch: Float,
        priority: Int = 0,
        speed: Float = INSTANT_SPEED - 10f,
        silent: Boolean = this.silent,
        restore: Boolean = false,
    ) {
        deferred.remove(owner)
        val existing = requests[owner]
        if (existing == null) {
            requests[owner] =
                Request(
                    owner,
                    yaw,
                    pitch.coerceIn(-90f, 90f),
                    priority,
                    speed,
                    tickCounter,
                    silent,
                    restore,
                )
            return
        }

        existing.yaw = yaw
        existing.pitch = pitch.coerceIn(-90f, 90f)
        existing.priority = priority
        existing.speed = speed
        existing.submittedTick = tickCounter
        existing.silent = silent
        existing.restore = restore
    }

    /** Owners let go in a tick that already sent an item use, released at the next tick (Grim BadPacketsJ). */
    private val deferred = HashSet<Any>()
    private var deferredUntil = Int.MIN_VALUE

    /** Drops [owner]'s claim; the next [resolve] eases back instead of snapping. */
    fun withdraw(owner: Any) {
        val player = mc.player
        // A use packet carries this tick's rotation; turning away before the tick's movement packet flags it.
        if (player != null && PacketLedger.tick.used && active?.owner === owner && requests.containsKey(owner)) {
            deferred.add(owner)
            deferredUntil = player.tickCount + 1
            return
        }
        deferred.remove(owner)
        requests.remove(owner)
        if (active?.owner === owner) {
            active = null
            settledTicks = 0
            resetCurve()
        }
    }

    /** Resolves once per movement tick. */
    fun resolveForTick(player: LocalPlayer) {
        // Compare the instance too: a respawned player restarts tickCount at zero.
        if (player.tickCount == resolvedForTick && player === resolvedPlayer) return
        resolvedForTick = player.tickCount
        resolvedPlayer = player
        if (deferred.isNotEmpty() && player.tickCount > deferredUntil) {
            val owners = deferred.toList()
            deferred.clear()
            owners.forEach { withdraw(it) }
        }
        resolve()
        trackRender(player)
    }

    // The server's rotation of the local player at the last two ticks, for drawing it between them.
    private var renderYaw = 0f
    private var renderPitch = 0f
    private var prevRenderYaw = 0f
    private var prevRenderPitch = 0f
    private var renderSpoofed = false

    /** Whether the local player's model is drawn with the server's rotation this frame. */
    val drawsServerRotation: Boolean get() = showRotation && renderSpoofed

    fun renderYaw(partialTick: Float): Float = prevRenderYaw + (renderYaw - prevRenderYaw) * partialTick

    fun renderPitch(partialTick: Float): Float = prevRenderPitch + (renderPitch - prevRenderPitch) * partialTick

    /** Notes the rotation this tick sends. */
    private fun trackRender(player: LocalPlayer) {
        if (!renderSpoofed) {
            renderYaw = player.yRot
            renderPitch = player.xRot
        }
        prevRenderYaw = renderYaw
        prevRenderPitch = renderPitch
        renderSpoofed = spoofing
        renderYaw = if (renderSpoofed) yaw else player.yRot
        renderPitch = if (renderSpoofed) pitch else player.xRot
    }

    /** `aiStep` head: resolve, then run physics under the server rotation if [moveFix] is on. */
    fun beginPhysics(player: LocalPlayer) {
        resolveForTick(player)

        if (moveFix == MoveFix.OFF || player.isPassenger) return
        applyServerRotation(player)
    }

    fun endPhysics(player: LocalPlayer) {
        if (!holdingClient) return

        // applyInput eased hand sway toward the server rotation; redo it from the camera's.
        player.xBob = player.xBobO + (heldPitch - player.xBobO) * 0.5f
        player.yBob = player.yBobO + (heldYaw - player.yBobO) * 0.5f

        restoreClientRotation(player)
    }

    /** Whether the physics tick is currently running under the server rotation. */
    val correctingPhysics: Boolean get() = holdingClient

    /** The camera's own yaw, even while the server's is on the player. */
    fun cameraYaw(player: LocalPlayer): Float = when {
        holdingClient -> heldYaw
        asideCamera -> asideYaw
        else -> player.yRot
    }

    /** The camera's own pitch, even while the server's is on the player. */
    fun cameraPitch(player: LocalPlayer): Float = when {
        holdingClient -> heldPitch
        asideCamera -> asidePitch
        else -> player.xRot
    }

    /** Picks the winning request and steps one tick. Call through [resolveForTick]. */
    fun resolve() {
        val player = mc.player ?: return

        tickCounter++

        val iterator = requests.entries.iterator()
        while (iterator.hasNext()) {
            val request = iterator.next().value
            if (tickCounter - request.submittedTick > REQUEST_EXPIRY_TICKS) iterator.remove()
        }

        var winner: Request? = null
        for (request in requests.values) {
            val best = winner
            if (best == null || request.priority > best.priority) winner = request
        }

        val previous = active
        active = winner

        val step = if (quantize) mouseStep() else 0f

        if (winner == null) {
            if (previous != null) resetCurve()
            if (engaged) release(player, step)
            return
        }

        if (!engaged) {
            // Idle until now, so the server holds the camera's rotation.
            yaw = player.yRot
            pitch = player.xRot
            intendedYaw = player.yRot
            intendedPitch = player.xRot
            engaged = true
            silentMode = winner.silent
            settledTicks = 0
            resetCurve()
        } else if (previous == null || previous.owner !== winner.owner) {
            // New owner or interrupted release: continue from the current wire rotation.
            settledTicks = 0
            resetCurve()
        }

        if (winner.silent != silentMode) switchMode(player, winner.silent)

        if (!silentMode && !appliedYaw.isNaN()) {
            // Keep mouse movement made during the hijack.
            intendedYaw += player.yRot - appliedYaw
            intendedPitch = (intendedPitch + (player.xRot - appliedPitch)).coerceIn(-90f, 90f)
        }

        val remaining = stepToward(winner.yaw, winner.pitch, winner.speed, step)

        if (silentMode) {
            appliedYaw = Float.NaN
            appliedPitch = Float.NaN
            pendingRestore = false
        } else {
            player.yRot = yaw
            player.xRot = pitch
            appliedYaw = yaw
            appliedPitch = pitch
            pendingRestore = winner.restore
        }

        settledTicks = if (remaining <= landingZone(step)) settledTicks + 1 else 0
    }

    /** Switches between silent and visible aim mid-engagement without moving the wire rotation. */
    private fun switchMode(
        player: LocalPlayer,
        toSilent: Boolean,
    ) {
        if (toSilent && !appliedYaw.isNaN()) {
            // The head was ours; hand it back to what the player intended.
            player.yRot = intendedYaw
            player.xRot = intendedPitch
        } else if (!toSilent) {
            // The head was the player's until now, so that is what they mean; an older value would snap it back later.
            intendedYaw = player.yRot
            intendedPitch = player.xRot
        }

        silentMode = toSilent
        appliedYaw = Float.NaN
        appliedPitch = Float.NaN
        pendingRestore = false
    }

    /** Eases back once no request remains. */
    private fun release(
        player: LocalPlayer,
        step: Float,
    ) {
        if (silentMode) {
            val remaining = stepToward(player.yRot, player.xRot, restoreSpeed, step)
            if (remaining <= landingZone(step)) {
                alignWinding(player)
                disengage()
            }
            return
        }

        if (!pendingRestore || appliedYaw.isNaN()) {
            disengage()
            return
        }

        // Keep following mouse movement during the glide.
        intendedYaw += player.yRot - appliedYaw
        intendedPitch = (intendedPitch + (player.xRot - appliedPitch)).coerceIn(-90f, 90f)

        val remaining = stepToward(intendedYaw, intendedPitch, restoreSpeed, step)

        player.yRot = yaw
        player.xRot = pitch
        appliedYaw = yaw
        appliedPitch = pitch

        if (remaining <= landingZone(step)) {
            player.yRot = intendedYaw
            player.xRot = intendedPitch
            disengage()
        }
    }

    /** Shifts the camera yaw by whole turns to match the wire yaw before releasing. */
    private fun alignWinding(player: LocalPlayer) {
        val turns = ((player.yRot - yaw) / 360f).roundToInt()
        if (turns == 0) return

        val shift = turns * 360f
        player.yRot -= shift
        player.yRotO -= shift
    }

    private fun disengage() {
        engaged = false
        pendingRestore = false
        appliedYaw = Float.NaN
        appliedPitch = Float.NaN
        settledTicks = 0
        resetCurve()
    }

    /** Puts the server rotation on the player so vanilla builds (and dedupes) packets from it. */
    fun applyServerRotation(player: LocalPlayer) {
        // Recover if a previous restore never ran.
        restoreClientRotation(player)

        if (!spoofing) return

        heldYaw = player.yRot
        heldPitch = player.xRot
        holdingClient = true

        player.yRot = yaw
        player.xRot = pitch
    }

    fun restoreClientRotation(player: LocalPlayer) {
        if (!holdingClient) return

        player.yRot = heldYaw
        player.xRot = heldPitch
        holdingClient = false
    }

    /** The camera rotation [withServerRotation] set aside, for [cameraYaw] and [cameraPitch]. */
    @PublishedApi
    internal var asideCamera = false

    @PublishedApi
    internal var asideYaw = 0f

    @PublishedApi
    internal var asidePitch = 0f

    /** Runs [action] with the server's rotation on the player while spoofing. */
    inline fun <T> withServerRotation(action: () -> T): T {
        val player = Minecraft.getInstance().player
        if (player == null || asideCamera || !shouldApplyServerRotation()) return action()

        val realYaw = player.yRot
        val realPitch = player.xRot
        asideYaw = realYaw
        asidePitch = realPitch
        asideCamera = true

        player.yRot = serverYaw
        player.xRot = serverPitch
        try {
            return action()
        } finally {
            player.yRot = realYaw
            player.xRot = realPitch
            asideCamera = false
        }
    }

    fun shouldApplyServerRotation(): Boolean = spoofing && serverKnown && !holdingClient

    /** Last rotation sent in a movement packet (x = yaw, y = pitch), or null. */
    fun heldLook(): Vec2? = if (serverKnown) Vec2(serverYaw, serverPitch) else null

    /** Ticks since a different look than the one held last went out, whoever asked for it. */
    fun heldTicks(): Long = tickCounter - heldSinceTick

    /**
     * The look Grim takes as the last one when it checks a move made at [yaw]/[pitch] (x = yaw, y = pitch), or null
     * before any went out. Rotations are only sent when changed, so an unchanged look leaves the last where the latest
     * turn put it.
     */
    fun lastLookFor(
        yaw: Float,
        pitch: Float,
    ): Vec2? = when {
        !serverKnown -> null
        yaw != serverYaw || pitch != serverPitch -> Vec2(serverYaw, serverPitch)
        else -> Vec2(priorYaw, priorPitch)
    }

    /** A rotation a movement packet carried: when ([tickCounter]), and whether it was a silent one. */
    private class SentLook(
        val yaw: Float,
        val pitch: Float,
        val silent: Boolean,
        val tick: Long,
    )

    /** The rotations the last [ECHO_HISTORY] movement packets carried, newest last. */
    private val sentLooks = ArrayDeque<SentLook>()

    /**
     * Whether a server teleport's absolute [yaw]/[pitch] echoes a silent rotation we sent: a setback hands back the
     * last rotation the server took from us, which is not where the player looks. The server's own rotations match none
     * of them.
     */
    fun echoesSilent(
        yaw: Float,
        pitch: Float,
    ): Boolean = synchronized(sentLooks) {
        sentLooks.any {
            it.silent && tickCounter - it.tick <= ECHO_TICKS && abs(Mth.wrapDegrees(it.yaw - yaw)) < ECHO_EPSILON && abs(it.pitch - pitch) < ECHO_EPSILON
        }
    }

    /** Records the rotation an outgoing movement packet actually carried. */
    fun recordSent(
        yaw: Float,
        pitch: Float,
    ) {
        synchronized(sentLooks) {
            sentLooks.addLast(SentLook(yaw, pitch, spoofing, tickCounter))
            while (sentLooks.size > ECHO_HISTORY) sentLooks.removeFirst()
        }
        if (!serverKnown || yaw != serverYaw || pitch != serverPitch) heldSinceTick = tickCounter
        priorYaw = if (serverKnown) serverYaw else yaw
        priorPitch = if (serverKnown) serverPitch else pitch
        serverYaw = yaw
        serverPitch = pitch
        serverKnown = true
    }

    /** Steps [yaw]/[pitch] toward the target along a straight line, limited by ease-in, ease-out and `speed`. */
    private fun stepToward(
        targetYaw: Float,
        targetPitch: Float,
        speed: Float,
        quantizeStep: Float,
    ): Float {
        val clampedPitch = targetPitch.coerceIn(-90f, 90f)

        val deltaYaw = Mth.wrapDegrees(targetYaw - yaw)
        val deltaPitch = clampedPitch - pitch
        val distance = sqrt(deltaYaw * deltaYaw + deltaPitch * deltaPitch)

        // Add the target's own motion so a moving target can still be settled on.
        val drift =
            if (lastTargetYaw.isNaN()) {
                0f
            } else {
                val driftYaw = Mth.wrapDegrees(targetYaw - lastTargetYaw)
                val driftPitch = clampedPitch - lastTargetPitch
                sqrt(driftYaw * driftYaw + driftPitch * driftPitch)
            }

        lastTargetYaw = targetYaw
        lastTargetPitch = clampedPitch

        if (distance <= 0f) {
            lastStep = 0f
            return 0f
        }

        val floor = max(REACHED_EPSILON, quantizeStep)

        // Snap the last stretch only once it is within one mouse step.
        val move =
            if (speed >= INSTANT_SPEED || distance <= landingZone(quantizeStep)) {
                distance
            } else {
                val eased = max(distance * (1f - smoothing) + drift, floor)
                val ramped = lastStep + max(speed * acceleration, floor)
                min(min(eased, ramped), min(speed, distance))
            }

        lastStep = move

        val scale = move / distance

        yaw =
            if (move >= distance) {
                yaw + deltaYaw
            } else {
                snap(yaw, yaw + deltaYaw * scale, quantizeStep)
            }

        pitch =
            if (move >= distance) {
                clampedPitch
            } else {
                snap(pitch, pitch + deltaPitch * scale, quantizeStep).coerceIn(-90f, 90f)
            }

        yaw = unrepeatedYaw(yaw)

        return max(abs(Mth.wrapDegrees(targetYaw - yaw)), abs(clampedPitch - pitch))
    }

    /**
     * [yaw] for the next look packet, one mouse step short when its turn would repeat the one before the last
     * placement: Grim's experimental `DuplicateRotPlace` flags equal turns of over 2 degrees, as when a ring is placed
     * a quarter turn apart.
     */
    fun unrepeatedYaw(yaw: Float): Float {
        if (!AntiCheatConfig.experimental || PacketLedger.movementPackets == 0L) return yaw
        val turn = yaw - PacketLedger.lastYaw
        if (!PacketLedger.repeatsPlacedTurn(abs(turn), AVOID_TURN_MARGIN)) return yaw
        val step = if (quantize) max(mouseStep(), MIN_TURN_CHANGE) else MIN_TURN_CHANGE
        return yaw - sign(turn) * step
    }

    private fun landingZone(quantizeStep: Float): Float = max(REACHED_EPSILON, quantizeStep)

    /** Drops the curve's memory so the next turn eases in from a standstill. */
    private fun resetCurve() {
        lastStep = 0f
        lastTargetYaw = Float.NaN
        lastTargetPitch = Float.NaN
    }

    fun mouseStep(): Float {
        val sensitivity = mc.options.sensitivity().get()
        val scaled = sensitivity * 0.6 + 0.2
        return (scaled * scaled * scaled * 1.2).toFloat()
    }

    /** Rounds a step to whole mouse-resolution increments (GCD). Unwrapped. */
    private fun snap(
        from: Float,
        to: Float,
        step: Float,
    ): Float {
        if (step <= 0f) return to

        val steps = ((to - from) / step).roundToInt()
        if (steps == 0) return from

        return from + steps * step
    }

    fun isSettled(
        owner: Any,
        minTicks: Int = 1,
    ): Boolean = active?.owner === owner && settledTicks >= minTicks

    fun owns(owner: Any): Boolean = active?.owner === owner

    /** True if another owner holds the head and will keep it at the next [resolve]. */
    fun isOutranked(owner: Any): Boolean {
        val holder = active ?: return false
        if (holder.owner === owner) return false

        val mine = requests[owner] ?: return true

        // Ties go to the existing holder.
        return holder.priority >= mine.priority
    }

    fun isActive(): Boolean = active != null

    override fun onReset(reason: ResetReason) {
        deferred.clear()
        synchronized(sentLooks) { sentLooks.clear() }
        requests.clear()
        active = null
        engaged = false
        silentMode = true
        settledTicks = 0
        yaw = 0f
        pitch = 0f
        intendedYaw = 0f
        intendedPitch = 0f
        appliedYaw = Float.NaN
        appliedPitch = Float.NaN
        pendingRestore = false
        holdingClient = false
        serverKnown = false
        resolvedForTick = Int.MIN_VALUE
        resolvedPlayer = null
        renderSpoofed = false
        resetCurve()
    }
}
