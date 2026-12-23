package dev.delicate.util.anticheat

/**
 * Server ticks, counted from client ones. TickShift and Timer change the client's clock while the server's dig timing
 * stays the same, so a dig timed in client ticks would finish early.
 */
class ServerTicks {
    private var ticks = 0.0

    /** The count, one client tick on. */
    fun advance(): Int {
        ticks += 1.0 / TimerBalance.clockMultiplier.coerceAtLeast(MIN_CLOCK)
        return ticks.toInt()
    }

    fun reset() {
        ticks = 0.0
    }

    private companion object {
        const val MIN_CLOCK = 0.01
    }
}
