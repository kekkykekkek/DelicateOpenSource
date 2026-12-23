package dev.delicate.util.player

import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.entity.PositionMoveRotation
import net.minecraft.world.phys.Vec3
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * ElytraFly's Ramp: speed built past the set Speed a little each tick while you keep flying. Letting go or hitting
 * something starts it over.
 *
 * Setbacks teach it what the server allows, after VolytraFly by Volizray (CC0 1.0,
 * github.com/Volizray/VolytraFly-Addon). Paper sets a glide back past about 17 blocks a tick, or 10 when two moves
 * reach it in one tick, so after a setback above that line moves stay under it for a moment. When setbacks cost more
 * ground than the speed gains, the ramp holds under the line for a while. Setbacks at or under the line mean a stricter
 * server, and each run of them takes a tenth off until it has been quiet for a while.
 */
class SpeedRamp {
    private var current = 0.0

    /** What the setbacks allow, until [capUntilMs]. */
    private var cap = Double.MAX_VALUE
    private var capUntilMs = 0L

    /** When the cap last changed: setbacks just after were already on their way. */
    private var cappedAtMs = NEVER

    /** When the last hold under the line ends: a setback above it soon after starts the hold again at once. */
    private var bunchUntilMs = NEVER

    /** Until then, after a setback above the line, every move stays just under it. */
    private var settleUntilMs = 0L

    /** When the ramp last flew above the line, and how fast. */
    private var aboveAtMs = NEVER
    private var aboveSpeed = 0.0

    /** Blocks the setbacks took back, fading over [LOSS_MS]. */
    private var lost = 0.0
    private var lostAtMs = 0L

    /** When the latest setbacks at or under the line came, oldest first. */
    private val recent = ArrayDeque<Long>()

    /** What it has built to, or 0 while it is not building. */
    val speed: Double
        @Synchronized get() = current

    /** Back to the start; a new flight also forgets what its setbacks taught. */
    @Synchronized
    fun reset(forgetSetbacks: Boolean = false) {
        current = 0.0
        if (!forgetSetbacks) return
        cap = Double.MAX_VALUE
        capUntilMs = 0L
        cappedAtMs = NEVER
        bunchUntilMs = NEVER
        settleUntilMs = 0L
        aboveAtMs = NEVER
        aboveSpeed = 0.0
        lost = 0.0
        recent.clear()
    }

    /** This tick's speed: [floor] at once, then [rate] more a tick up to [top], or up to what the setbacks allow. */
    @Synchronized
    fun next(
        floor: Double,
        top: Double,
        rate: Double,
        nowMs: Long = System.currentTimeMillis(),
    ): Double {
        if (nowMs >= capUntilMs) cap = Double.MAX_VALUE
        val limit = minOf(top, allowed(nowMs)).coerceAtLeast(floor)
        current = if (current < floor) floor else minOf(limit, current + rate)
        if (current > BUNCH_LINE) {
            aboveAtMs = nowMs
            aboveSpeed = current
        }
        return current
    }

    /**
     * The server set the flight back by [back] blocks. A jump further than a setback could take the flight back (16 blocks
     * plus 10 ticks of flight, as most teleports and respawns are) teaches nothing. Packets arrive off the game thread,
     * hence the locks.
     */
    @Synchronized
    fun setBack(
        floor: Double,
        back: Double,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        // A setback is for a move flown up to a round trip and a tick or two ago: if the ramp was above the line then, judge
        // it there. Under the line for longer than that, setbacks still coming mean a stricter server.
        val at = if (nowMs - aboveAtMs <= IN_FLIGHT_MS) maxOf(current, aboveSpeed) else current
        if (at <= floor || back > RUBBERBAND_REACH + at * RUBBERBAND_TICKS) return
        if (nowMs >= capUntilMs) cap = Double.MAX_VALUE
        // Moves sent before the cap changed are still being judged.
        if (nowMs - cappedAtMs < CAP_GRACE_MS) return
        lost = lost * exp(-(nowMs - lostAtMs).toDouble() / LOSS_MS) + back
        lostAtMs = nowMs
        if (at > BUNCH_LINE) {
            // Blocks a tick the setbacks cost, against what flying above the line gains.
            val costs = lost / (LOSS_MS / TICK_MS)
            if (costs > at - BUNCH_CAP || nowMs - bunchUntilMs in 0..PROBE_MS) hold(BUNCH_CAP, BUNCH_HOLD_MS, nowMs, under = true)
        } else {
            recent.addLast(nowMs)
            while (nowMs - recent.first() > RUN_MS) recent.removeFirst()
            if (recent.size >= RUN_COUNT) hold(maxOf(floor, minOf(cap, at) * STRICT_SHARE), STRICT_HOLD_MS, nowMs, under = false)
        }
        // Only a setback while still above the line settles; one for a move already on its way does not start it over.
        if (current > BUNCH_LINE) settleUntilMs = nowMs + SETTLE_MS
        current = maxOf(floor, minOf(at * KEEP_SHARE, allowed(nowMs)))
    }

    /** While settling after a setback above the line, the most a move may be: the caller cuts each move it makes to it. */
    @Synchronized
    fun settleCap(nowMs: Long = System.currentTimeMillis()): Double? = if (nowMs < settleUntilMs) BUNCH_CAP else null

    /**
     * A combat module flies [move] this tick in place of the keys: the Ramp builds on from its speed, as it would have
     * from the keys', rather than on to its top while the module flies slower and then jumping there in one move, which
     * the server sets back.
     */
    @Synchronized
    fun flew(
        move: Vec3,
        floor: Double,
        rate: Double,
    ) {
        if (current > 0.0) current = minOf(current, maxOf(floor, sqrt(move.x * move.x + move.z * move.z) + rate))
    }

    /**
     * [move] cut to what the Ramp allows this tick: no longer in all than its speed, and under the line while settling.
     * The server measures the whole move, so a climb or dive on top of the level speed counts.
     */
    @Synchronized
    fun bound(
        move: Vec3,
        floor: Double,
        nowMs: Long = System.currentTimeMillis(),
    ): Vec3 {
        val cap = listOfNotNull(settleCap(nowMs), current.takeIf { it > floor }).minOrNull() ?: return move
        return within(move, cap)
    }

    private fun allowed(nowMs: Long): Double = if (nowMs < settleUntilMs) minOf(cap, BUNCH_CAP) else cap

    private fun hold(
        speed: Double,
        forMs: Long,
        nowMs: Long,
        under: Boolean,
    ) {
        cap = speed
        capUntilMs = nowMs + forMs
        cappedAtMs = nowMs
        if (under) bunchUntilMs = capUntilMs
        lost = 0.0
        recent.clear()
    }

    companion object {
        /** [move] no longer than [cap] blocks a tick in all, cutting its level part and keeping its climb or dive. */
        fun within(
            move: Vec3,
            cap: Double,
        ): Vec3 {
            val flat = sqrt(move.x * move.x + move.z * move.z)
            val room = sqrt(max(0.0, cap * cap - move.y * move.y))
            return if (flat <= room) move else Vec3(move.x * room / flat, move.y, move.z * room / flat)
        }

        /** How far [packet] moves [player], in blocks. */
        fun back(
            player: LocalPlayer,
            packet: ClientboundPlayerPositionPacket,
        ): Double {
            val to = PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(player), packet.change(), packet.relatives()).position()
            return to.distanceTo(player.position())
        }

        private const val NEVER = Long.MIN_VALUE / 2

        /** A single setback keeps this share of the speed. */
        private const val KEEP_SHARE = 0.95

        /** Paper's limit on a glide when two moves reach it in one tick (blocks a tick), and where the ramp holds for it. */
        private const val BUNCH_LINE = 10.0
        private const val BUNCH_CAP = 9.95
        private const val BUNCH_HOLD_MS = 10_000L

        /** How long every move stays under the line after a setback above it, and how old a move a setback can be for. */
        private const val SETTLE_MS = 200L
        private const val IN_FLIGHT_MS = 400L

        /** How long the setbacks' cost is remembered, and how soon after a hold ends one setback brings it back. */
        private const val LOSS_MS = 1_000.0
        private const val PROBE_MS = 3_000L
        private const val TICK_MS = 50.0
        private const val CAP_GRACE_MS = 500L

        /** This many setbacks at or under the line within [RUN_MS] take [STRICT_SHARE] off for [STRICT_HOLD_MS]. */
        private const val RUN_COUNT = 3
        private const val RUN_MS = 3_000L
        private const val STRICT_SHARE = 0.9
        private const val STRICT_HOLD_MS = 30_000L

        /** A rubberband lands no further back than this many blocks, plus this many ticks of flight. */
        private const val RUBBERBAND_REACH = 16.0
        private const val RUBBERBAND_TICKS = 10.0
    }
}
