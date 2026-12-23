package dev.delicate.util.player

/**
 * SpeedMine's watch on the spot it just mined, for the Instant rebreak: a block put back there breaks to one STOP, as
 * the server still counts the old dig. Has no game dependencies: times in milliseconds, ticks as SpeedMine counts them,
 * pongs as [dev.delicate.util.anticheat.PacketLedger.pongs] does.
 *
 * - A finish is in flight until its air comes back. Grim turns the block to air on arrival, so a second finish before
 *   then flags `AirLiquidBreak`.
 * - Grim applies a block change when the client answers the ping sent just ahead of it, and flags a dig sent between
 *   ticks without a preceding pong (`Post`). A block put back straight after a ping can be broken at once; otherwise
 *   once a pong has followed.
 * - The tool stays on the spot for [ARM_TICKS] from the finish, from the spot turning to air, or from a block put back.
 * - A block still standing a round trip and [FALLBACK_TICKS] ticks after its finish was refused, so a fresh dig takes
 *   over.
 */
class RebreakWatch {
    private var sentMs = NONE
    private var answeredPongs = NONE
    private var refillPongs = NONE
    private var refillKnown = false
    private var armedFrom = NO_TICK
    private var open = false

    /** The click number of the finish in flight, for [ClickAcks]. */
    var sequence = -1
        private set

    fun reset() {
        sentMs = NONE
        answeredPongs = NONE
        refillPongs = NONE
        refillKnown = false
        armedFrom = NO_TICK
        open = false
        sequence = -1
    }

    /** A finish went out on the spot at [nowMs] in [tick], as click [sequence]. */
    fun sent(
        nowMs: Long,
        tick: Int,
        sequence: Int,
    ) {
        sentMs = nowMs
        this.sequence = sequence
        answeredPongs = NONE
        refillPongs = NONE
        refillKnown = false
        armedFrom = tick
        open = false
    }

    /** The spot is air: the finish worked. The hold counts from the tick it is first seen so. */
    fun opened(tick: Int) {
        sentMs = NONE
        refillPongs = NONE
        refillKnown = false
        if (open) return
        open = true
        armedFrom = tick
    }

    /**
     * A block is back in the spot in [tick], seen when [pongs] pongs had gone out; [afterPing] when its update came
     * straight after an answered ping. A finish still in flight sees its own block.
     */
    fun refilled(
        tick: Int,
        pongs: Long,
        afterPing: Boolean = false,
    ) {
        if (sentMs != NONE || refillPongs != NONE) return
        open = false
        refillPongs = pongs
        refillKnown = afterPing
        armedFrom = tick
    }

    /** Notes that the server has [answered] the finish in flight, when [pongs] pongs had gone out. */
    fun answer(
        answered: Boolean,
        pongs: Long,
    ) {
        if (answered && sentMs != NONE && answeredPongs == NONE) answeredPongs = pongs
    }

    /** Whether a finish on the spot is in flight: sent, and its air not back yet. */
    val inFlight: Boolean get() = sentMs != NONE

    /**
     * Whether the finish in flight was refused: the block still stands [rttMs] and [FALLBACK_TICKS] ticks of [tickMs]
     * after it, and the answer and a pong have followed, so Grim is ready for a fresh START ([pingSilent]: the server
     * sends no transactions). With no answer at all it gives up later.
     */
    fun failed(
        nowMs: Long,
        rttMs: Double,
        tickMs: Double,
        pongs: Long,
        pingSilent: Boolean,
    ): Boolean {
        if (sentMs == NONE) return false
        val waited = nowMs - sentMs
        if (waited < rttMs + FALLBACK_TICKS * tickMs) return false
        val caughtUp = answeredPongs != NONE && (pingSilent || pongs > answeredPongs)
        return caughtUp || waited >= rttMs + GIVE_UP_MS
    }

    /** Whether the server has the block put back as the client does: its ping is answered, or a pong has gone out since. */
    fun refillSeen(
        pongs: Long,
        pingSilent: Boolean,
    ): Boolean = refillPongs != NONE && (pingSilent || refillKnown || pongs > refillPongs)

    /** Whether the tool stays on the spot in [tick]. */
    fun armed(tick: Int): Boolean = armedFrom != NO_TICK && tick - armedFrom in 0..ARM_TICKS

    /**
     * Whether a tool swapped in from the inventory for the rebreak stays in hand in [tick]: a block put back is still
     * [standing] and its STOP has not gone out, for at most [ARM_TICKS].
     */
    fun keepsSwap(
        tick: Int,
        standing: Boolean,
    ): Boolean = standing && sentMs == NONE && refillPongs != NONE && armed(tick)

    companion object {
        /** Ticks the tool waits on the spot: a block put back lands in a few, an enemy far away in a second or so. */
        const val ARM_TICKS = 20

        /** Ticks past a round trip a refused finish is waited on: the server answers within the tick that gets it. */
        const val FALLBACK_TICKS = 2

        /** Past a round trip, how long a finish with no answer at all is waited on before a fresh dig. */
        const val GIVE_UP_MS = 1000L

        private const val NONE = -1L
        private const val NO_TICK = Int.MIN_VALUE
    }
}
