package dev.delicate.util.anticheat

/**
 * A sliding-window packet counter for NoCheatPlus's rate checks. [windows] and [limits] pair up, and stamps are kept
 * for the longest window plus [slack].
 */
class RateMeter(
    val check: String,
    val windows: LongArray,
    private val limits: IntArray,
    private val slack: Long,
) {
    private val stamps = ArrayDeque<Long>()

    fun record(now: Long) {
        stamps.addLast(now)
        prune(now)
    }

    /** The first window that [extra] more stamps would overfill once stretched by [stretch], or -1. */
    fun overfilled(
        now: Long,
        extra: Int,
        stretch: Long,
    ): Int {
        prune(now)
        for (i in windows.indices) {
            if (countWithin(now, windows[i] + stretch) + extra > limits[i]) return i
        }
        return -1
    }

    fun describe(
        index: Int,
        now: Long,
    ): String = "${countWithin(now, windows[index])} in ${windows[index]} ms, limit ${limits[index]}"

    private fun countWithin(
        now: Long,
        window: Long,
    ): Int {
        var count = 0
        for (i in stamps.indices.reversed()) {
            if (now - stamps[i] > window) break
            count++
        }
        return count
    }

    private fun prune(now: Long) {
        val horizon = windows.max() + slack
        while (stamps.isNotEmpty() && now - stamps.first() > horizon) stamps.removeFirst()
    }

    fun clear() = stamps.clear()
}
