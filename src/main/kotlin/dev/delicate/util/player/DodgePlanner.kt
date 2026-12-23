package dev.delicate.util.player

import dev.delicate.util.entity.ProjectileThreat
import net.minecraft.util.Mth
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * ArrowAvoid's sidestep: a move a tick that takes the flight clear of every projectile's path, inside the heights and
 * out of blocks, allowing for ping and the ElytraFly mode's response.
 */
class DodgePlanner {
    enum class Danger { HIT, NEAR, CLEAR }

    /** A projectile's predicted way; own: we shot it, so its steps before it has left our box never count. */
    class Threat(
        val path: List<Vec3>,
        val own: Boolean = false,
    )

    /** How the flight answers a move: lag ticks before it starts, then blend of the way each tick (1 = at once). Yaw in Minecraft degrees. */
    class Response(
        val horizontal: Double,
        val vertical: Double,
        val blend: Double,
        val lag: Int,
        val turnStep: Double?,
        val facing: Double,
        val glide: Boolean,
    )

    /** One way to go: the velocity a tick, its heading (null straight up or down) and 0 level, 1 climbing, 2 diving. */
    private class Candidate(
        val move: Vec3,
        val yaw: Double?,
        val climb: Int,
    )

    private class Option(
        val candidate: Candidate,
        val offsets: Array<Vec3>,
        val gap: Double,
    )

    private var last: Candidate? = null

    fun reset() {
        last = null
    }

    /** HIT on a hit course moving at [rest] a tick, NEAR inside [SAFE_GAP], CLEAR otherwise. */
    fun danger(
        box: AABB,
        rest: Vec3,
        threats: List<Threat>,
    ): Danger {
        val still = { k: Int -> rest.scale(k.toDouble()) }
        if (threats.any { ProjectileThreat.hitTick(it.path, box, still, it.own) != null }) return Danger.HIT
        val least = threats.minOfOrNull { ProjectileThreat.gap(it.path, box, still, it.own) } ?: Double.POSITIVE_INFINITY
        return if (least < SAFE_GAP) Danger.NEAR else Danger.CLEAR
    }

    /** The move to fly this tick, or null to hold course: no way clear enough that stays out of blocks and the band. */
    fun dodge(
        box: AABB,
        ours: Vec3,
        rest: Vec3,
        threats: List<Threat>,
        response: Response,
        floor: Double,
        ceiling: Double,
        safe: (Vec3) -> Boolean,
    ): Vec3? {
        if (threats.isEmpty()) return null
        val still = { k: Int -> rest.scale(k.toDouble()) }
        val gaps = threats.map { ProjectileThreat.gap(it.path, box, still, it.own) }
        val hits = threats.map { ProjectileThreat.hitTick(it.path, box, still, it.own) }
        val stay = gaps.min()
        val hitting = threats.indices.filter { hits[it] != null }
        val lines = if (hitting.isNotEmpty()) hitting else listOf(gaps.indices.minBy { gaps[it] })
        val nearest = hitting.minByOrNull { hits[it]!! } ?: lines.first()
        val length = max(SAFE_TICKS + 1, threats.maxOf { it.path.size })
        val options =
            candidates(ours, response).mapNotNull { c ->
                val offsets = offsets(c, ours, response, length)
                if (!response.glide && (1..SAFE_TICKS).any { box.minY + offsets[it].y !in floor..ceiling }) return@mapNotNull null
                val gap = threats.minOf { t -> ProjectileThreat.gap(t.path, box, { k -> offsets[min(k, length)] }, t.own) }
                Option(c, offsets, gap)
            }
        val clear = options.filter { it.gap >= SAFE_GAP }
        val pool =
            if (clear.isNotEmpty()) {
                clear.sortedWith(order(box, ours, threats, lines, nearest))
            } else {
                options.filter { it.gap >= stay + IMPROVE }.sortedByDescending { it.gap }
            }
        val pick = pool.firstOrNull { safe(it.offsets[SAFE_TICKS]) } ?: return null
        last = pick.candidate
        return pick.candidate.move
    }

    private fun candidates(
        ours: Vec3,
        r: Response,
    ): List<Candidate> {
        val out = ArrayList<Candidate>()
        for (i in 0 until HEADINGS) {
            val yaw = r.facing + i * 360.0 / HEADINGS
            val rad = Math.toRadians(yaw)
            val x = -sin(rad) * r.horizontal
            val z = cos(rad) * r.horizontal
            if (r.glide) {
                out += Candidate(Vec3(x, ours.y, z), yaw, 0)
            } else {
                out += Candidate(Vec3(x, 0.0, z), yaw, 0)
                out += Candidate(Vec3(x, r.vertical, z), yaw, 1)
                out += Candidate(Vec3(x, -r.vertical, z), yaw, 2)
            }
        }
        if (!r.glide && r.turnStep == null) {
            out += Candidate(Vec3(0.0, r.vertical, 0.0), null, 1)
            out += Candidate(Vec3(0.0, -r.vertical, 0.0), null, 2)
        }
        return out
    }

    /** Where the flight is k ticks on, for k up to [length]: ours through the lag and the turn, then blending in. */
    private fun offsets(
        c: Candidate,
        ours: Vec3,
        r: Response,
        length: Int,
    ): Array<Vec3> {
        val turn =
            if (r.turnStep != null && c.yaw != null) {
                max(0, ceil(abs(Mth.wrapDegrees(c.yaw - r.facing)) / r.turnStep).toInt() - 1)
            } else {
                0
            }
        val hold = r.lag + turn
        val out = Array(length + 1) { Vec3.ZERO }
        var v = ours
        for (k in 1..length) {
            if (k > hold) v = v.add(c.move.subtract(v).scale(r.blend))
            out[k] = out[k - 1].add(v)
        }
        return out
    }

    private fun order(
        box: AABB,
        ours: Vec3,
        threats: List<Threat>,
        lines: List<Int>,
        nearest: Int,
    ): Comparator<Option> {
        val lineYaws = lines.mapNotNull { yawOf(direction(threats[it].path)) }
        val moving = hypot(ours.x, ours.z) >= MIN_ACROSS
        val oursYaw = yawOf(ours) ?: 0.0
        // A hover steps off the nearest shot's line, to the side it already leans to (ArrowDodge's lean).
        val path = threats[nearest].path
        val way = direction(path)
        val across = Vec3(-way.z, 0.0, way.x).let { if (it.lengthSqr() < 1e-12) Vec3(1.0, 0.0, 0.0) else it.normalize() }
        val lean = if (box.center.subtract(path[0]).dot(across) >= 0.0) 1.0 else -1.0
        val leanYaw = yawOf(across.scale(lean)) ?: 0.0
        val keep = last
        return compareBy<Option>(
            { o ->
                val c = o.candidate
                if (keep != null && kept(keep, c)) 0 else 1
            },
            { o -> o.candidate.yaw?.let { y -> if (lineYaws.any { lineAngle(y, it) < ALONG_DEGREES }) 1 else 0 } ?: 0 },
            { o ->
                val y = o.candidate.yaw
                when {
                    y == null -> 90.0
                    moving -> round(abs(Mth.wrapDegrees(y - oursYaw)))
                    else -> round(lineAngle(y, leanYaw))
                }
            },
            { o -> o.candidate.yaw?.let { y -> if (!moving && abs(Mth.wrapDegrees(y - leanYaw)) > 90.0) 1 else 0 } ?: 0 },
            { o -> o.candidate.climb },
        )
    }

    private fun kept(
        a: Candidate,
        b: Candidate,
    ): Boolean {
        if (a.climb != b.climb) return false
        val ay = a.yaw
        val by = b.yaw
        if (ay == null || by == null) return ay == null && by == null
        return abs(Mth.wrapDegrees(ay - by)) < KEEP_DEGREES
    }

    private fun direction(path: List<Vec3>): Vec3 = if (path.size < 2) Vec3.ZERO else path[1].subtract(path[0])

    companion object {
        const val SAFE_GAP = 1.0
        const val HEADINGS = 16
        const val SAFE_TICKS = 10
        const val IMPROVE = 0.25
        const val KEEP_DEGREES = 30.0
        const val ALONG_DEGREES = 45.0
        const val MIN_ACROSS = 0.1
        const val GLIDE_BLEND = 0.1
        const val ROCKET_BLEND = 0.5
        const val ROCKET_WAIT_TICKS = 2
        const val TURN_STEP = 45.0

        fun responseFor(
            mode: String,
            boosted: Boolean,
            limits: Pair<Double, Double>,
            glideSpeed: Double,
            facing: Double,
            rttTicks: Int,
        ): Response? = when (mode) {
            "Control", "Packet" -> Response(limits.first, limits.second, 1.0, rttTicks, null, facing, false)

            ElytraDrive.MODE_GRIM -> {
                val wait = if (boosted) 0 else ROCKET_WAIT_TICKS + rttTicks
                Response(limits.first, limits.second, 1.0, rttTicks + 1 + wait, TURN_STEP, facing, false)
            }

            "Firework" -> Response(glideSpeed, 0.0, if (boosted) ROCKET_BLEND else GLIDE_BLEND, rttTicks + 1, TURN_STEP, facing, true)

            "Pitch40" -> Response(glideSpeed, 0.0, GLIDE_BLEND, rttTicks + 1, TURN_STEP, facing, true)

            else -> null
        }

        /** Minecraft yaw of [v] across, or null when it does not go across. */
        private fun yawOf(v: Vec3): Double? = if (hypot(v.x, v.z) < 1e-9) null else Math.toDegrees(atan2(-v.x, v.z))

        /** The angle between two lines (either way along each), 0 to 90. */
        private fun lineAngle(
            a: Double,
            b: Double,
        ): Double {
            val d = abs(Mth.wrapDegrees(a - b))
            return min(d, 180.0 - d)
        }

        private fun round(v: Double) = Math.round(v * 1e6) / 1e6
    }
}
