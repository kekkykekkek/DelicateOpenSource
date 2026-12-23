package dev.delicate.util

/**
 * Tells a frozen area from a quiet one on region-threaded servers (Folia), where one area can stall while the rest of
 * the server runs.
 *
 * Entities that stop by themselves do so one after another; a frozen area stops every mover at once. So silence only
 * counts after steady movement from several entities, and any word from a tracked entity, which a live server resends
 * every few seconds, ends it.
 */
class RegionWatch(
    private val maxGapMs: Long = MAX_GAP_MS,
    private val steadyMs: Long = STEADY_MS,
    private val minSources: Int = MIN_SOURCES,
    private val finalWindowMs: Long = FINAL_WINDOW_MS,
) {
    // The most recent movements, oldest overwritten first.
    private val ids = IntArray(RECENT)
    private val times = LongArray(RECENT)
    private var next = 0
    private var count = 0

    /** When the current run of movement began, each no further than [maxGapMs] from the one before. */
    private var runStart = 0L
    private var last = 0L

    /** The last word of any kind from the entities around you, movement or not. */
    private var lastAlive = 0L

    /** Entity [id] moved at [now]. Network thread. */
    @Synchronized
    fun update(
        id: Int,
        now: Long,
    ) {
        if (last == 0L || now - last > maxGapMs) runStart = now
        last = now
        lastAlive = now
        ids[next] = id
        times[next] = now
        next = (next + 1) % RECENT
        if (count < RECENT) count++
    }

    /** An entity was heard from without moving, such as the server's periodic re-send. Network thread. */
    @Synchronized
    fun heartbeat(now: Long) {
        lastAlive = now
    }

    /** The scene around you changed: entities left, chunks unloaded or you were moved. Silence after this says nothing. */
    @Synchronized
    fun interrupt() {
        runStart = 0L
        last = 0L
        lastAlive = 0L
        count = 0
    }

    /** How long the entities have been silent, if they stopped the way a frozen area stops them; 0 otherwise. */
    @Synchronized
    fun silenceMs(now: Long): Long {
        if (last == 0L || last - runStart < steadyMs) return 0L
        // Heard from after the movement ended, beyond the tick it ended in: the area is alive and merely still.
        if (lastAlive - last > SAME_TICK_MS) return 0L
        if (sourcesBefore(last) < minSources) return 0L
        return (now - last).coerceAtLeast(0L)
    }

    /** Different entities among the movements in the last [finalWindowMs] up to [end]. */
    private fun sourcesBefore(end: Long): Int {
        val seen = IntArray(minSources)
        var found = 0
        for (k in 0 until count) {
            val i = (next - 1 - k + RECENT) % RECENT
            if (end - times[i] > finalWindowMs) break
            val id = ids[i]
            var known = false
            for (j in 0 until found) {
                if (seen[j] == id) {
                    known = true
                    break
                }
            }
            if (known) continue
            seen[found++] = id
            if (found >= minSources) return found
        }
        return found
    }

    companion object {
        /** Longest gap between two movements that still keeps a run going. */
        const val MAX_GAP_MS = 500L

        /** How long movement must have kept coming before its stopping means anything. */
        const val STEADY_MS = 3_000L

        /** Different entities that must have moved in the final instant: one entity stopping is not a frozen area. */
        const val MIN_SOURCES = 3

        /** The final instant: a moving mob is sent every three ticks and a player every two, so all are heard within it. */
        const val FINAL_WINDOW_MS = 300L

        /** Packets of one server tick arrive within this of each other. */
        private const val SAME_TICK_MS = 50L

        /** Movements remembered; a busy area fills it within the final instant, which is all that is read. */
        private const val RECENT = 256
    }
}
