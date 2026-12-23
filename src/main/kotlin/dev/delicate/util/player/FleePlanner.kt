package dev.delicate.util.player

import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Which way ElytraAvoid flies from nearby players: away from each, the nearer weighing more, with a slight upward bias.
 * Positions are predicted up to 1.5 s ahead but at most half way to the closest pass, so one flying straight at you
 * still shows the side it comes from. Heading toward any of them costs extra, so between two players you go sideways.
 */
class FleePlanner {
    /** A player to keep away from: where the server has it and its motion, in blocks a tick. */
    class Threat(
        val position: Vec3,
        val velocity: Vec3,
    )

    /** The level heading (a unit vector) of the last move: near-ties keep to it, so the flight does not waver. */
    private var heading: Vec3? = null

    fun reset() {
        heading = null
    }

    /**
     * This tick's move away from [threats], from [from] where we last moved [ours]: full speed across and a climb or
     * dive within [vertical], keeping between [floor] and [ceiling] for the next 1.5 s. Full speed is [horizontal], or
     * [pace] for a heading in flights that are faster some ways than others. Picks the best move [open] accepts (chunks
     * loaded), or the best of all when it accepts none.
     */
    fun flee(
        from: Vec3,
        threats: List<Threat>,
        horizontal: Double,
        vertical: Double,
        floor: Double = Double.NEGATIVE_INFINITY,
        ceiling: Double = Double.POSITIVE_INFINITY,
        ours: Vec3 = Vec3.ZERO,
        pace: ((Double, Double) -> Double)? = null,
        open: (Vec3) -> Boolean = { true },
    ): Vec3 {
        if (threats.isEmpty() || horizontal < EPSILON) return Vec3.ZERO
        val aways = ArrayList<Vec3>(threats.size)
        val weights = DoubleArray(threats.size)
        var total = 0.0
        threats.forEachIndexed { i, threat ->
            val away = from.subtract(predict(threat, from, ours))
            val gap = away.length()
            aways += awayFrom(away, gap)
            val near = max(gap, NEAR)
            weights[i] = 1.0 / (near * near)
            total += weights[i]
        }
        var sum = Vec3.ZERO
        for (i in weights.indices) {
            weights[i] /= total
            sum = sum.add(aways[i].scale(weights[i]))
        }

        // The steepest dive and climb that stay between floor and ceiling over the look-ahead. Over the ceiling the
        // climb only stops, as a dive could take us into someone below.
        val lowest = max(-vertical, (floor - from.y) / LOOKAHEAD_TICKS).coerceAtMost(vertical)
        val highest = min(vertical, max(0.0, (ceiling - from.y) / LOOKAHEAD_TICKS)).coerceAtLeast(lowest)
        val rises = RISES.map { (it * vertical).coerceIn(lowest, highest) }.distinct()

        val moves = ArrayList<Vec3>(rises.size * (YAWS + 2) + 1)
        fun speedOn(direction: Vec3) = pace?.invoke(direction.x, direction.z)?.coerceIn(0.0, horizontal) ?: horizontal
        fun across(direction: Vec3) {
            val speed = speedOn(direction)
            for (y in rises) moves += Vec3(direction.x * speed, y, direction.z * speed)
        }
        level(sum)?.let { direction ->
            across(direction)
            // The sum's own slope as well, for a player straight above or below.
            val flat = sqrt(sum.x * sum.x + sum.z * sum.z)
            val speed = speedOn(direction)
            moves += Vec3(direction.x * speed, (speed * sum.y / flat).coerceIn(lowest, highest), direction.z * speed)
        }
        heading?.let(::across)
        for (k in 0 until YAWS) {
            val angle = Math.PI * 2 * k / YAWS
            across(Vec3(-sin(angle), 0.0, cos(angle)))
        }

        val ranked = moves.sortedByDescending { score(it, aways, weights, horizontal, vertical) }
        val pick = ranked.firstOrNull(open) ?: ranked.first()
        heading = level(pick) ?: heading
        return pick
    }

    /**
     * The way away from a player [gap] off along [away]. When right on us their side says little, so go across, or on
     * as we were.
     */
    private fun awayFrom(
        away: Vec3,
        gap: Double,
    ): Vec3 {
        if (gap >= CLOSE) return away.scale(1.0 / gap)
        val flat = sqrt(away.x * away.x + away.z * away.z)
        return if (flat > MIN_GAP) Vec3(away.x / flat, 0.0, away.z / flat) else heading ?: UP
    }

    /**
     * How good [move] is: how fast it takes us away from each player (in shares of [horizontal]), weighted, with extra
     * cost for going toward any, and small bonuses for climbing, keeping on and speed.
     */
    private fun score(
        move: Vec3,
        aways: List<Vec3>,
        weights: DoubleArray,
        horizontal: Double,
        vertical: Double,
    ): Double {
        var score = 0.0
        for (i in aways.indices) {
            val opening = move.dot(aways[i]) / horizontal
            score += weights[i] * if (opening >= 0.0) opening else opening - TOWARD * opening * opening
        }
        if (vertical > EPSILON) score += UP_BIAS * move.y / vertical
        heading?.let { score += STEADY * (move.x * it.x + move.z * it.z) / horizontal }
        return score + PACE * sqrt(move.x * move.x + move.z * move.z) / horizontal
    }

    companion object {
        /** How far ahead a player's place is predicted at most: 1.5 s. */
        const val PREDICT_TICKS = 30.0

        /** The share of the way to its nearest pass that a player's place is predicted along. */
        const val APPROACH_SHARE = 0.5

        /**
         * Where [threat] will be against us at [from], moving [ours]: led on its relative motion, at most
         * [PREDICT_TICKS] ahead and [APPROACH_SHARE] of the way to its closest pass. One drawing away stays where it
         * is.
         */
        fun predict(
            threat: Threat,
            from: Vec3,
            ours: Vec3 = Vec3.ZERO,
        ): Vec3 {
            val velocity = threat.velocity.subtract(ours)
            val speedSq = velocity.lengthSqr()
            if (speedSq < MIN_SPEED_SQ) return threat.position
            val nearestIn = from.subtract(threat.position).dot(velocity) / speedSq
            val ticks = (nearestIn * APPROACH_SHARE).coerceIn(0.0, PREDICT_TICKS)
            return threat.position.add(velocity.scale(ticks))
        }

        /**
         * How far a player at [at] moving [velocity] will be from us at [from], moving [ours], after [lead] ticks.
         * Never led past its closest pass, or a fast one close behind would seem to be in front already.
         */
        fun gap(
            at: Vec3,
            velocity: Vec3,
            from: Vec3,
            ours: Vec3,
            lead: Double,
        ): Double {
            val relative = velocity.subtract(ours)
            val speedSq = relative.lengthSqr()
            val ticks = if (speedSq < MIN_SPEED_SQ) 0.0 else (from.subtract(at).dot(relative) / speedSq).coerceIn(0.0, max(0.0, lead))
            return at.add(relative.scale(ticks)).distanceTo(from)
        }

        /**
         * This tick's move from [from] toward [spot]: straight at it as fast as [horizontal] and [vertical] allow, and
         * on the last stretch exactly onto it.
         */
        fun toward(
            from: Vec3,
            spot: Vec3,
            horizontal: Double,
            vertical: Double,
        ): Vec3 {
            val way = spot.subtract(from)
            val flat = sqrt(way.x * way.x + way.z * way.z)
            val rise = abs(way.y)
            val acrossScale = if (flat > EPSILON) horizontal / flat else Double.MAX_VALUE
            val riseScale = if (rise > EPSILON) vertical / rise else Double.MAX_VALUE
            return way.scale(min(1.0, min(acrossScale, riseScale)))
        }

        /** [move]'s heading across, as a unit vector, or null when it goes straight up or down. */
        private fun level(move: Vec3): Vec3? {
            val flat = sqrt(move.x * move.x + move.z * move.z)
            return if (flat < EPSILON) null else Vec3(move.x / flat, 0.0, move.z / flat)
        }

        /** Climb and dive rates tried with each heading, as shares of the vertical top speed. */
        private val RISES = doubleArrayOf(1.0, 0.5, 0.0, -0.5, -1.0)

        /** Headings tried all the way round: every 15 degrees, besides the weighted sum's own and the last one flown. */
        private const val YAWS = 24

        /** Ticks the floor and the ceiling are kept to: as far as the clearance looks ahead. */
        private const val LOOKAHEAD_TICKS = 30.0

        /** Going straight at a player counts this many times worse than the plain sum says. */
        private const val TOWARD = 4.0

        /** What a full climb adds: it settles ties between up and down when the players are level with us. */
        private const val UP_BIAS = 0.1

        /** What keeping to the last heading adds: only near-ties go to it. */
        private const val STEADY = 0.02

        /**
         * What full speed adds over standing still. Breaks ties in favour of a faster heading (Grim mode between its
         * axes), as only speed opens the gap from a pursuer behind.
         */
        private const val PACE = 0.1

        /** Closer than this a player weighs no more: one on top of us must not drown out the rest. */
        private const val NEAR = 2.0
        private const val MIN_GAP = 1.0e-3

        /** Within this of us, a player is right on us: fled from across only (see [awayFrom]). */
        private const val CLOSE = 4.0
        private const val MIN_SPEED_SQ = 1.0e-4
        private const val EPSILON = 1.0e-6
        private val UP = Vec3(0.0, 1.0, 0.0)
    }
}
