package dev.delicate.util.anticheat

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.client.Minecraft
import kotlin.math.max
import kotlin.math.min

/** Grim's Timer balance (`checks/impl/timer/Timer.java`), kept on this side of the wire. */
object TimerBalance : Resettable {
    const val TICK_MS = 50.0

    /** Grim's default `TimerA.drift`. A server can change it without telling the client. */
    private const val DRIFT_MS = 120.0

    /** Share of the bank ever treated as spendable. */
    private const val SAFETY = 0.8

    private val mc: Minecraft get() = Minecraft.getInstance()

    private var headroomMs = 0.0
    private var lastPacketNanos = 0L
    private var primed = false

    private var lastLimitNanos = 0L
    private var lastLimit = 1.0

    /** Whether the most recent tick packet would have been flagged by Grim. */
    private var lastOverdrew = false

    /** The clock multiplier the tick-clock mixin applied this frame; 1 when nothing touches it. */
    var clockMultiplier = 1.0

    /** Whether the most recent tick packet overdrew while the clock was running fast. */
    val overdrewWhileFast: Boolean get() = lastOverdrew && clockMultiplier > 1.0

    /** Round trip in milliseconds, from the server's own ping figure; zero when unknown. */
    private fun rttMs(): Double {
        val player = mc.player ?: return 0.0
        val info = mc.connection?.getPlayerInfo(player.uuid) ?: return 0.0
        return info.latency.coerceIn(0, TIMER_LIMIT_PING_MS).toDouble()
    }

    /** How far behind real time Grim will let the balance fall. */
    private fun ceilingMs(): Double = DRIFT_MS + rttMs()

    /** Headroom as of right now, including the real time since the last tick packet. */
    private fun availableMs(now: Long = System.nanoTime()): Double {
        if (!primed) return ceilingMs()
        return min(headroomMs + (now - lastPacketNanos) / 1e6, ceilingMs())
    }

    /** What a timer trick may spend without eating into the part kept back. */
    fun spendableMs(now: Long = System.nanoTime()): Double = availableMs(now) - (1.0 - SAFETY) * ceilingMs()

    /** Whether the bank is as full as Grim will let it get. */
    fun isFull(): Boolean = availableMs() >= ceilingMs() - TICK_MS / 2

    /** Called by [PacketLedger] exactly where Grim counts a tick packet. */
    fun onTickPacket() {
        val now = System.nanoTime()
        if (!primed) {
            headroomMs = ceilingMs()
            lastPacketNanos = now
            primed = true
        }

        val after = headroomMs + (now - lastPacketNanos) / 1e6 - TICK_MS
        lastPacketNanos = now

        lastOverdrew = after < 0.0

        headroomMs = min(after + if (lastOverdrew) TICK_MS else 0.0, ceilingMs())
    }

    /** The fastest clock [requested] can have this frame without Grim flagging it. */
    fun limit(requested: Double): Double {
        if (requested <= 1.0) return requested

        val now = System.nanoTime()
        val frameMs = (now - lastLimitNanos) / 1e6
        if (lastLimitNanos != 0L && frameMs < MIN_FRAME_MS) return min(requested, lastLimit)
        lastLimitNanos = now

        val frame = frameMs.coerceIn(MIN_FRAME_MS, TICK_MS)
        lastLimit = min(requested, max(1.0, (spendableMs(now) - TICK_MS) / frame))
        return lastLimit
    }

    override fun onReset(reason: ResetReason) {
        headroomMs = 0.0
        lastPacketNanos = 0L
        primed = false
        lastLimitNanos = 0L
        lastLimit = 1.0
        lastOverdrew = false
        clockMultiplier = 1.0
    }

    private const val MIN_FRAME_MS = 1.0

    /** Grim's `TimerLimit` stops the balance trailing by more than a second of ping. */
    private const val TIMER_LIMIT_PING_MS = 1000
}
