package dev.delicate.util.player

/**
 * Whether a flee may stop climbing away from someone below: only while they are no faster across than we are. Uses
 * their fastest speed since they got under us, as they only match ours once there. Takes [SETTLE_TICKS] in a row of
 * [OUTRUN] to bring the cap in and [CAUGHT_UP] to lift it, so it doesn't flicker.
 */
class ClimbCap {
    private var capped = false
    private var slowerTicks = 0
    private var fastest = 0.0

    fun reset() {
        capped = false
        slowerTicks = 0
        fastest = 0.0
    }

    /** Whether the climb is capped now, with [ours] our speed across and [theirs] the fastest across of those below. */
    fun capped(
        ours: Double,
        theirs: Double,
    ): Boolean {
        fastest = maxOf(fastest, theirs)
        // No reading yet (a stalled or dropped update reads as standing still): keep what we had.
        if (ours <= 0.0 || fastest <= 0.0) return capped
        val share = fastest / ours
        if (capped) {
            if (share > CAUGHT_UP) {
                capped = false
                slowerTicks = 0
            }
        } else {
            slowerTicks = if (share <= OUTRUN) slowerTicks + 1 else 0
            capped = slowerTicks >= SETTLE_TICKS
        }
        return capped
    }

    companion object {
        /** At most this share of our speed across, they are no faster than us (1 % for the estimate's wobble). */
        const val OUTRUN = 1.01

        /** A cap holds until they reach this share of it: clearly faster. */
        const val CAUGHT_UP = 1.03

        /** Ticks in a row they must read no faster before the climb may stop. */
        const val SETTLE_TICKS = 10
    }
}
