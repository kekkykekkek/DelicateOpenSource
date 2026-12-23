package dev.delicate.util.player

import kotlin.math.max
import kotlin.math.min

/** The heights a flight keeps between for another module: under a ceiling and over a floor, turning short of each. */
object FleeHeights {
    /** Near a height limit, ElytraFly's climb and dive keys slow over its last this many ticks: no momentum carries past. */
    const val LEVEL_OFF_TICKS = 10.0

    /**
     * The lowest and highest a flight heads for: [minHeight] and [maxHeight] the limits, [worldFloor] the world's own,
     * and [margin] how far a climb or dive carries on once it turns. The floor is never over the ceiling.
     */
    fun band(
        minHeight: Double,
        worldFloor: Double,
        maxHeight: Double,
        margin: Double,
    ): Pair<Double, Double> {
        val top = maxHeight - margin
        return max(minHeight + margin, worldFloor).coerceAtMost(top) to top
    }

    /** No limit: every height. */
    val ANY: ClosedFloatingPointRange<Double> = Double.NEGATIVE_INFINITY..Double.POSITIVE_INFINITY

    /** The heights each module flying the flight for you keeps it between, by module. */
    private val claims = LinkedHashMap<Any, ClosedFloatingPointRange<Double>>()

    /** [owner] keeps the flight between [heights]; null lets go. */
    fun claim(
        owner: Any,
        heights: ClosedFloatingPointRange<Double>?,
    ) {
        if (heights == null) claims.remove(owner) else claims[owner] = heights
    }

    /**
     * Every claim at once: the highest floor and the lowest ceiling ([ANY] with none). A floor over another's ceiling
     * gives that one height.
     */
    val claimed: ClosedFloatingPointRange<Double>
        get() {
            if (claims.isEmpty()) return ANY
            val ceiling = claims.values.minOf { it.endInclusive }
            val floor = claims.values.maxOf { it.start }.coerceAtMost(ceiling)
            return floor..ceiling
        }

    fun clearClaims() = claims.clear()

    /** A flee's ceiling: [room] over the spot it left, and never over [top]. */
    fun ceiling(
        spotY: Double,
        room: Double,
        top: Double,
    ): Double = min(spotY + room, top)
}
