package dev.delicate.util.combat

import dev.delicate.util.rotation.RotationUtil
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Where a spear's target will be when the server tests the hit. Other players are drawn a few ticks behind the server,
 * and the test runs a round trip later still.
 *
 * [predict] extends the last two server positions in a straight line. [aimPoint] also reads the course as a turn kept
 * up or easing off (see [Course]), scores each against the positions that followed, and leans on whichever has lately
 * been right.
 */
class SpearAim {
    private var entityId = -1
    private var last: Vec3? = null
    private var lastTick = 0
    private var changed = 0
    private var flying = false

    /** Server motion per tick, from the last two positions the server sent. */
    var velocity: Vec3 = Vec3.ZERO
        private set

    /**
     * How far off the last two server positions landed from our prediction, in blocks per tick of prediction squared
     * (the larger of the two): large just after a change of course.
     */
    private var surprise = Double.MAX_VALUE
    private var lastSurprise = Double.MAX_VALUE

    /** The server positions lately, oldest first, each at its server tick counted from the first we held. */
    private val track = ArrayDeque<Sample>()
    private var serverTime = 0.0

    /** How far off each [Course] has lately been at about [horizon] ticks on: squared blocks, the latest weighing most. */
    private val misses = DoubleArray(Course.entries.size)
    private var scored = 0

    /** The lead the aim last asked for: each [Course] is judged by how well it does that far ahead. */
    internal var horizon = DEFAULT_HORIZON

    fun reset() {
        entityId = -1
        last = null
        velocity = Vec3.ZERO
        surprise = Double.MAX_VALUE
        lastSurprise = Double.MAX_VALUE
        restartTrack()
    }

    /** Follows [entity]'s server position; call once a tick with the player's [tick] count. */
    fun update(
        entity: Entity,
        tick: Int,
    ) = observe(entity.id, serverPosition(entity), tick, entity.type.updateInterval().coerceAtLeast(1), (entity as? LivingEntity)?.isFallFlying == true)

    /** [update] with what it reads off the entity: the server position [pos] of entity [id], sent every [interval] ticks. */
    internal fun observe(
        id: Int,
        pos: Vec3,
        tick: Int,
        interval: Int,
        gliding: Boolean,
    ) {
        if (id != entityId) {
            reset()
            entityId = id
        }
        flying = gliding
        val previous = last
        if (previous == null) {
            last = pos
            lastTick = tick
            changed = tick
            track.addLast(Sample(serverTime, pos))
            return
        }
        if (previous.distanceToSqr(pos) > MOVED_SQ) {
            val gap = serverTicks(pos.subtract(previous), tick - lastTick, interval, velocity)
            val step = pos.subtract(previous).scale(1.0 / gap).takeUnless { it.lengthSqr() > MAX_SPEED * MAX_SPEED } ?: Vec3.ZERO
            val expected = previous.add(velocity.scale(gap.toDouble()))
            lastSurprise = surprise
            // Across only: a jump's rise and fall on foot is no change of course.
            val off = Vec3(pos.x - expected.x, 0.0, pos.z - expected.z).length()
            surprise = if (velocity == Vec3.ZERO && step != Vec3.ZERO) Double.MAX_VALUE else off / (gap * gap)
            // The first move after standing: nothing before it says how it flies now.
            if (velocity == Vec3.ZERO) restartTrack()
            velocity = step
            last = pos
            lastTick = tick
            changed = tick
            serverTime += gap
            // A teleport: its track starts again where it landed.
            if (step == Vec3.ZERO) restartTrack() else track.addLast(Sample(serverTime, pos))
            while (track.size > TRACK) track.removeFirst()
            judge()
        } else if (tick - changed > interval * 2 + 1) {
            // The server only sends a player that moves.
            velocity = Vec3.ZERO
        }
    }

    /**
     * Ticks from the server position we hold to the server tick that reads this tick's movement packet: its age, one
     * tick each way for tick boundaries, and the round trip.
     */
    fun leadTicks(tick: Int): Double {
        val rtt = NetworkModel.rttMs() / NetworkModel.tickMs()
        return (ageTicks(tick) + BOUNDARY_TICKS + rtt).coerceAtMost(MAX_LEAD).also { horizon = it }
    }

    /** Ticks since the server position we hold came in, at most [MAX_AGE]. */
    fun ageTicks(tick: Int): Int = (tick - changed).coerceIn(0, MAX_AGE)

    /**
     * The target's server position [ticks] from the one we hold, at constant velocity. Chases steer by this, as their
     * passes learn their lead against it.
     */
    fun predict(ticks: Double): Vec3 = (last ?: Vec3.ZERO).add(velocity.scale(ticks))

    /**
     * Where the aim leads: the target's server position in [ticks], each [Course]'s reading weighed by how close it has
     * lately come.
     */
    fun aimPoint(ticks: Double): Vec3 {
        val from = last ?: return Vec3.ZERO
        val straight = from.add(velocity.scale(ticks))
        if (velocity == Vec3.ZERO || scored < MIN_SCORED || track.size < 3) return straight
        val n = track.lastIndex
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var total = 0.0
        for (course in Course.entries) {
            val at = if (course == Course.STRAIGHT) straight else course.at(track, n, ticks, flying) ?: straight
            val miss = misses[course.ordinal] + MISS_FLOOR
            val weight = Math.pow(miss, -POWER)
            x += at.x * weight
            y += at.y * weight
            z += at.z * weight
            total += weight
        }
        return Vec3(x / total, y / total, z / total)
    }

    /**
     * How far off [predict] may be in [ticks], from its recent error, which grows with the square of how far ahead we
     * look.
     */
    fun doubt(ticks: Double): Double {
        val worst = maxOf(surprise, lastSurprise)
        return if (worst == Double.MAX_VALUE) Double.MAX_VALUE else worst * ticks * ticks
    }

    /**
     * [entity]'s box where the server will have it in [ticks]. The drawn box trails it by interpolation and the round
     * trip, several blocks for a glider.
     */
    fun box(
        entity: Entity,
        ticks: Double,
    ): AABB = entity.boundingBox.move(aimPoint(ticks).subtract(entity.position()))

    /**
     * Yaw and pitch for this tick's packet, aiming at the middle of a box [height] tall. The charge's ray uses this
     * packet's pitch but the previous one's yaw, so the pitch aims at this tick's meeting and the yaw at the next.
     */
    fun look(
        eye: Vec3,
        move: Vec3,
        height: Double,
        lead: Double,
    ): Pair<Float, Float> {
        val now = aimPoint(lead).add(0.0, height / 2, 0.0)
        val next = aimPoint(lead + 1).add(0.0, height / 2, 0.0)
        val pitch = RotationUtil.rotationsTo(eye, now).second
        val yaw = RotationUtil.rotationsTo(eye.add(move), next).first
        return yaw to pitch
    }

    private fun restartTrack() {
        track.clear()
        last?.let { track.addLast(Sample(serverTime, it)) }
        misses.fill(0.0)
        scored = 0
    }

    /**
     * Scores each [Course] on the position that just came in: where it would have put the target from the track about
     * [horizon] ticks before.
     */
    private fun judge() {
        val n = track.lastIndex
        val now = track[n]
        val wanted = horizon.coerceIn(MIN_HORIZON, MAX_HORIZON)
        var from = -1
        var closest = Double.MAX_VALUE
        for (k in n - 1 downTo 2) {
            val ahead = now.t - track[k].t
            val off = abs(ahead - wanted)
            if (off < closest) {
                closest = off
                from = k
            }
            if (ahead > wanted) break
        }
        if (from < 2) return
        val ahead = now.t - track[from].t
        val straight = Course.STRAIGHT.at(track, from, ahead, flying) ?: return
        val said = Course.entries.map { it.at(track, from, ahead, flying) ?: straight }
        // Where they all said the same, it shows nothing about which reads it better.
        if (said.all { it.distanceToSqr(straight) < AGREE * AGREE }) return
        for (course in Course.entries) {
            val miss = said[course.ordinal].distanceToSqr(now.pos)
            val i = course.ordinal
            misses[i] = if (scored == 0) miss else misses[i] + (miss - misses[i]) * MISS_WEIGHT
        }
        scored++
    }

    internal class Sample(
        val t: Double,
        val pos: Vec3,
    )

    /** Ways of reading where a target goes from its track, each [at] `ticks` after sample `n` (null: too little to go on). */
    internal enum class Course {
        /** On at the speed and heading of its last move. */
        STRAIGHT {
            override fun at(
                track: List<Sample>,
                n: Int,
                ticks: Double,
                gliding: Boolean,
            ): Vec3? {
                if (n < 1) return null
                return track[n].pos.add(step(track, n).scale(ticks))
            }
        },

        /**
         * Keeps turning as between its last two moves, at the same rate and speed, if the move before turned so too.
         * Held for at most [MAX_TURN].
         */
        ARC {
            override fun at(
                track: List<Sample>,
                n: Int,
                ticks: Double,
                gliding: Boolean,
            ): Vec3? = turning(track, n, ticks, gliding, Double.MAX_VALUE)
        },

        /** Turning as [ARC], but the turn easing off over [EASE] ticks: the end of a break or a swing. */
        EASED {
            override fun at(
                track: List<Sample>,
                n: Int,
                ticks: Double,
                gliding: Boolean,
            ): Vec3? = turning(track, n, ticks, gliding, EASE)
        }, ;

        abstract fun at(
            track: List<Sample>,
            n: Int,
            ticks: Double,
            gliding: Boolean,
        ): Vec3?

        protected fun step(
            track: List<Sample>,
            n: Int,
        ): Vec3 = track[n].pos.subtract(track[n - 1].pos).scale(1.0 / (track[n].t - track[n - 1].t))

        /**
         * Whether the move before was already turning the same way at about the same [rate] (around [axis]): a steady
         * bank or circle, not one break of a weave.
         */
        private fun steady(
            track: List<Sample>,
            n: Int,
            gliding: Boolean,
            axis: Vec3,
            rate: Double,
        ): Boolean {
            if (n < 3) return false
            val first = step(track, n - 2)
            val second = step(track, n - 1)
            val v0 = if (gliding) first else Vec3(first.x, 0.0, first.z)
            val v1 = if (gliding) second else Vec3(second.x, 0.0, second.z)
            if (v0.lengthSqr() < MIN_SPEED * MIN_SPEED || v1.lengthSqr() < MIN_SPEED * MIN_SPEED) return false
            val before = v0.cross(v1)
            val angle = atan2(before.length(), v0.dot(v1))
            val gap = (track[n - 1].t - track[n - 3].t) / 2
            val was = angle / gap
            return before.normalize().dot(axis.normalize()) > STEADY_AXIS && was > rate * STEADY_RATE && was < rate / STEADY_RATE
        }

        /**
         * Keeps turning as between its last two moves, the rate fading over [fade] ticks. On foot only its heading
         * turns. Held for at most [MAX_TURN].
         */
        protected fun turning(
            track: List<Sample>,
            n: Int,
            ticks: Double,
            gliding: Boolean,
            fade: Double,
        ): Vec3? {
            if (n < 2) return null
            val g1 = track[n - 1].t - track[n - 2].t
            val g2 = track[n].t - track[n - 1].t
            val before = step(track, n - 1)
            val now = step(track, n)
            val v1 = if (gliding) before else Vec3(before.x, 0.0, before.z)
            val v2 = if (gliding) now else Vec3(now.x, 0.0, now.z)
            val rise = if (gliding) 0.0 else now.y * ticks
            if (v1.lengthSqr() < MIN_SPEED * MIN_SPEED || v2.lengthSqr() < MIN_SPEED * MIN_SPEED) return null
            val axis = v1.cross(v2)
            val angle = atan2(axis.length(), v1.dot(v2))
            if (angle < MIN_ANGLE) return track[n].pos.add(now.scale(ticks))
            // Each move's average heading is its middle's: the two are half of each gap apart, and the last is half
            // its own gap old by its end.
            val rate = (angle / ((g1 + g2) / 2)).coerceAtMost(MAX_TURN_RATE)
            if (!steady(track, n, gliding, axis, rate)) return track[n].pos.add(now.scale(ticks))
            val side = axis.normalize().cross(v2)
            val start = rate * g2 / 2
            var turned = start
            var moved = Vec3.ZERO
            var s = 0.0
            while (s < ticks) {
                val dt = minOf(STEP, ticks - s)
                val r = if (fade == Double.MAX_VALUE) rate else rate * exp(-(s + dt / 2) / fade)
                val mid = minOf(turned + r * dt / 2, start + MAX_TURN)
                moved = moved.add(v2.scale(cos(mid) * dt)).add(side.scale(sin(mid) * dt))
                turned = minOf(turned + r * dt, start + MAX_TURN)
                s += dt
            }
            return track[n].pos.add(moved).add(0.0, rise, 0.0)
        }
    }

    companion object {
        /** Where the server last put [entity]: the end of its interpolation, or where it stands once that is done. */
        fun serverPosition(entity: Entity): Vec3 = entity.interpolation.target()?.position() ?: entity.position()

        /**
         * How many server ticks of motion an update [moved] that came [arrived] ticks after the last carries. Normally
         * one [interval], but the server also sends one at once for knockback; if early, it is whichever fits the
         * motion [before] best.
         */
        fun serverTicks(
            moved: Vec3,
            arrived: Int,
            interval: Int,
            before: Vec3,
        ): Int {
            if (arrived > interval * 2) return arrived
            if (arrived >= interval || arrived < 1 || before.lengthSqr() < MIN_SPEED * MIN_SPEED) return interval
            val speed = before.length()
            return if (abs(moved.length() / arrived - speed) < abs(moved.length() / interval - speed)) arrived else interval
        }

        /** Slower than this (blocks a tick) there is no speed to judge an early update's ticks by. */
        private const val MIN_SPEED = 0.3
        private const val MOVED_SQ = 1.0e-8
        private const val MAX_SPEED = 6.0
        private const val MAX_AGE = 6
        private const val BOUNDARY_TICKS = 2
        private const val MAX_LEAD = 12.0

        /** Server positions kept: about 20 ticks of a player's. */
        private const val TRACK = 10

        /** Courses judged on fewer positions than this have not shown which reads it best. */
        private const val MIN_SCORED = 2
        private const val MISS_WEIGHT = 0.35

        /** Squared blocks: a box's width is all the aim needs, so courses this close weigh about the same. */
        private const val MISS_FLOOR = 0.05
        private const val DEFAULT_HORIZON = 4.0
        private const val MIN_HORIZON = 2.0
        private const val MAX_HORIZON = 8.0

        /** Radians: turns smaller than this between two moves are flying straight. */
        private const val MIN_ANGLE = 1.0e-4

        /** Radians a tick: about 34 degrees, a glider's sharpest steady turn. */
        private const val MAX_TURN_RATE = 0.6

        /** Radians: a sixth of a turn. */
        private const val MAX_TURN = Math.PI / 3

        /** Blocks: courses whose leads all fall this close together show nothing about which reads it better. */
        private const val AGREE = 0.4

        /** Ticks over which [Course.EASED]'s turn fades. */
        private const val EASE = 3.0

        /** How sharply the lead leans on the course that has lately missed least. */
        private const val POWER = 4.0

        /** A steady turn keeps its axis this close (cosine) and its rate within this share of the last. */
        private const val STEADY_AXIS = 0.7
        private const val STEADY_RATE = 0.6

        /** Ticks: the step a turning course is followed through in. */
        private const val STEP = 0.25
    }
}
