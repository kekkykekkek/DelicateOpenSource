package dev.delicate.util.entity

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** A predicted future state: where, how fast, how far ahead, and how much to trust it. */
class MotionPrediction {
    var x = 0.0
    var y = 0.0
    var z = 0.0
    var vx = 0.0
    var vy = 0.0
    var vz = 0.0
    var horizon = 0
    var confidence = 1f

    /** Expected position error in blocks at this horizon. */
    var radius = 0.0
    var model = MotionModel.HOLD

    /** [entity]'s box moved to the predicted position. */
    fun box(entity: Entity): AABB = entity.boundingBox.move(x - entity.x, y - entity.y, z - entity.z)
}

enum class MotionModel { HOLD, LINEAR, DAMPED, ACCEL, STRAFE }

/** Movement history, adaptive prediction and predictability for every living entity. */
object EntityTracker : Resettable {
    private const val HISTORY = 24
    private const val SMOOTHING = 0.35
    private const val MAX_TICK_DELTA = 2.0
    private const val STALE_TICKS = 40L
    private const val WATCH_TICKS = 60L

    private const val GRAVITY = 0.08
    private const val VERTICAL_DRAG = 0.98
    private const val TERMINAL_VELOCITY = -3.92
    private const val GROUND_FRICTION = 0.546
    private const val AIR_FRICTION = 0.91
    private const val SPEED_CAP = 0.45

    private val BACKTEST_HORIZONS = intArrayOf(2, 5, 9)
    private val MODELS = MotionModel.entries.toTypedArray()
    private const val ERROR_SMOOTHING = 0.15f
    private const val MIN_BACKTESTS = 6
    private const val CONFIDENCE_SCALE = 0.5

    private class Track {
        val xs = DoubleArray(HISTORY)
        val ys = DoubleArray(HISTORY)
        val zs = DoubleArray(HISTORY)
        val ground = BooleanArray(HISTORY)
        var count = 0
        var head = -1

        var deltaX = 0.0
        var deltaY = 0.0
        var deltaZ = 0.0
        var rawDeltaY = 0.0
        var seenTick = 0L
        var watchedTick = Long.MIN_VALUE / 2

        val error = FloatArray(MODELS.size * BACKTEST_HORIZONS.size)
        val tests = IntArray(BACKTEST_HORIZONS.size)

        fun index(back: Int): Int = Math.floorMod(head - back, HISTORY)

        fun has(back: Int): Boolean = back < count
    }

    private val tracks = Int2ObjectOpenHashMap<Track>()
    private val livingBuffer = ArrayList<LivingEntity>(64)
    private var tickCounter = 0L
    private val step = DoubleArray(2)

    val living: List<LivingEntity> get() = livingBuffer

    fun tick() {
        val world = Minecraft.getInstance().level ?: return
        tickCounter++
        livingBuffer.clear()
        for (entity in world.entitiesForRendering()) {
            if (entity !is LivingEntity || !entity.isAlive) continue
            livingBuffer.add(entity)
            sample(entity)
        }
        if (tracks.size > livingBuffer.size * 2) prune()
    }

    /** Marks [entity] as a combat target: its predictors are backtested every tick. */
    fun watch(entity: Entity) {
        tracks.get(entity.id)?.watchedTick = tickCounter
    }

    private fun sample(entity: LivingEntity) {
        val track = tracks.get(entity.id) ?: Track().also { tracks.put(entity.id, it) }
        if (track.count > 0) {
            val last = track.index(0)
            val dx = entity.x - track.xs[last]
            val dy = entity.y - track.ys[last]
            val dz = entity.z - track.zs[last]
            if (abs(dx) > MAX_TICK_DELTA || abs(dy) > MAX_TICK_DELTA || abs(dz) > MAX_TICK_DELTA) {
                track.count = 0
                track.deltaX = 0.0
                track.deltaY = 0.0
                track.deltaZ = 0.0
                track.rawDeltaY = 0.0
            } else {
                track.rawDeltaY = dy
                track.deltaX += (dx - track.deltaX) * SMOOTHING
                track.deltaY += (dy - track.deltaY) * SMOOTHING
                track.deltaZ += (dz - track.deltaZ) * SMOOTHING
            }
        }
        track.head = (track.head + 1) % HISTORY
        track.xs[track.head] = entity.x
        track.ys[track.head] = entity.y
        track.zs[track.head] = entity.z
        track.ground[track.head] = entity.onGround()
        if (track.count < HISTORY) track.count++
        track.seenTick = tickCounter

        if (tickCounter - track.watchedTick <= WATCH_TICKS) analyse(track)
    }

    private fun analyse(track: Track) {
        if (!track.has(3)) return
        val c = track.index(0)

        for (b in BACKTEST_HORIZONS.indices) {
            val horizon = BACKTEST_HORIZONS[b]
            if (!track.has(horizon + 4)) continue
            val actualX = track.xs[c] - track.xs[track.index(horizon)]
            val actualZ = track.zs[c] - track.zs[track.index(horizon)]
            for (m in MODELS.indices) {
                displacement(track, horizon, MODELS[m], horizon, step)
                val ex = step[0] - actualX
                val ez = step[1] - actualZ
                val err = sqrt(ex * ex + ez * ez).toFloat()
                val i = m * BACKTEST_HORIZONS.size + b
                track.error[i] = if (track.tests[b] == 0) err else track.error[i] + (err - track.error[i]) * ERROR_SMOOTHING
            }
            track.tests[b]++
        }
    }

    /** Horizontal displacement over [horizon] ticks from the state [back] samples ago, under [model]. */
    private fun displacement(
        track: Track,
        back: Int,
        model: MotionModel,
        horizon: Int,
        out: DoubleArray,
    ) {
        out[0] = 0.0
        out[1] = 0.0
        if (model == MotionModel.HOLD || !track.has(back + 2)) return
        val a = track.index(back)
        val b = track.index(back + 1)
        val c = track.index(back + 2)
        val vx = track.xs[a] - track.xs[b]
        val vz = track.zs[a] - track.zs[b]
        when (model) {
            MotionModel.LINEAR -> {
                val ax = (track.xs[a] - track.xs[c]) / 2
                val az = (track.zs[a] - track.zs[c]) / 2
                out[0] = ax * horizon
                out[1] = az * horizon
            }

            MotionModel.DAMPED -> {
                val f = if (track.ground[a]) GROUND_FRICTION else AIR_FRICTION
                var sum = 0.0
                var k = f
                repeat(horizon) {
                    sum += k
                    k *= f
                }
                out[0] = vx * sum
                out[1] = vz * sum
            }

            MotionModel.ACCEL -> {
                var px = 0.0
                var pz = 0.0
                var sx = vx
                var sz = vz
                val ax = vx - (track.xs[b] - track.xs[c])
                val az = vz - (track.zs[b] - track.zs[c])
                val cap = maxOf(sqrt(vx * vx + vz * vz), SPEED_CAP)
                repeat(horizon) {
                    sx += ax
                    sz += az
                    val s = sqrt(sx * sx + sz * sz)
                    if (s > cap) {
                        sx *= cap / s
                        sz *= cap / s
                    }
                    px += sx
                    pz += sz
                }
                out[0] = px
                out[1] = pz
            }

            MotionModel.STRAFE -> strafe(track, back, horizon, vx, vz, out)

            MotionModel.HOLD -> Unit
        }
    }

    /** Assumes the side-to-side rhythm seen before [back] carries on: reverses on its period. */
    private fun strafe(
        track: Track,
        back: Int,
        horizon: Int,
        vx: Double,
        vz: Double,
        out: DoubleArray,
    ) {
        var lastFlip = -1
        var period = 0
        var flips = 0
        var k = back + 1
        while (k + 1 < track.count && k < back + 16 && flips < 3) {
            val i = track.index(k - 1)
            val j = track.index(k)
            val l = track.index(k + 1)
            val ax = track.xs[i] - track.xs[j]
            val az = track.zs[i] - track.zs[j]
            val bx = track.xs[j] - track.xs[l]
            val bz = track.zs[j] - track.zs[l]
            if (ax * bx + az * bz < -0.3 * sqrt((ax * ax + az * az) * (bx * bx + bz * bz)) + 1.0e-9) {
                if (lastFlip >= 0) period += k - lastFlip
                lastFlip = k
                flips++
            }
            k++
        }
        if (flips < 2 || lastFlip < 0) {
            out[0] = vx * horizon
            out[1] = vz * horizon
            return
        }
        val interval = maxOf(2, period / (flips - 1))
        var since = firstFlipAge(track, back)
        var sx = vx
        var sz = vz
        var px = 0.0
        var pz = 0.0
        repeat(horizon) {
            since++
            if (since >= interval) {
                sx = -sx
                sz = -sz
                since = 0
            }
            px += sx
            pz += sz
        }
        out[0] = px
        out[1] = pz
    }

    private fun firstFlipAge(
        track: Track,
        back: Int,
    ): Int {
        var k = back + 1
        while (k + 1 < track.count && k < back + 16) {
            val i = track.index(k - 1)
            val j = track.index(k)
            val l = track.index(k + 1)
            val ax = track.xs[i] - track.xs[j]
            val az = track.zs[i] - track.zs[j]
            val bx = track.xs[j] - track.xs[l]
            val bz = track.zs[j] - track.zs[l]
            if (ax * bx + az * bz < 0) return k - back
            k++
        }
        return 0
    }

    private fun bucket(ticks: Int): Int = when {
        ticks <= 3 -> 0
        ticks <= 7 -> 1
        else -> 2
    }

    /** The predictor that has done best for [track] at this horizon, and its recent error. */
    private fun best(
        track: Track,
        b: Int,
    ): Pair<MotionModel, Float> {
        if (track.tests[b] < MIN_BACKTESTS) return MotionModel.LINEAR to Float.NaN
        var best = 0
        for (m in 1 until MODELS.size) {
            if (track.error[m * BACKTEST_HORIZONS.size + b] < track.error[best * BACKTEST_HORIZONS.size + b]) best = m
        }
        return MODELS[best] to track.error[best * BACKTEST_HORIZONS.size + b]
    }

    /** Predicts [entity] [ticks] ahead with the predictor that fits it best, swept against collisions. */
    fun predictInto(
        entity: Entity,
        ticks: Int,
        out: MotionPrediction,
    ) {
        out.x = entity.x
        out.y = entity.y
        out.z = entity.z
        out.vx = 0.0
        out.vy = 0.0
        out.vz = 0.0
        out.horizon = ticks
        out.confidence = 1f
        out.radius = 0.0
        out.model = MotionModel.HOLD
        if (ticks <= 0) return
        val track = tracks.get(entity.id) ?: return
        if (!track.has(3)) return

        val b = bucket(ticks)
        val (model, error) = best(track, b)
        displacement(track, 0, model, ticks, step)
        var dx = step[0]
        var dz = step[1]

        var dy = 0.0
        if (!(entity.onGround() && track.rawDeltaY <= 0.0)) {
            var velocityY = track.rawDeltaY
            repeat(ticks) {
                velocityY = ((velocityY - GRAVITY) * VERTICAL_DRAG).coerceAtLeast(TERMINAL_VELOCITY)
                dy += velocityY
            }
            out.vy = velocityY
        }

        val move = Vec3(dx, dy, dz)
        if (move.lengthSqr() > 1.0e-8) {
            val swept = Entity.collideBoundingBox(entity, move, entity.boundingBox, entity.level(), emptyList())
            dx = swept.x
            dy = swept.y
            dz = swept.z
        }
        out.x += dx
        out.y += dy
        out.z += dz

        val h = track.index(0)
        val g = track.index(1)
        out.vx = track.xs[h] - track.xs[g]
        out.vz = track.zs[h] - track.zs[g]
        out.model = model

        if (error.isNaN()) {
            out.radius = sqrt(track.deltaX * track.deltaX + track.deltaZ * track.deltaZ) * ticks * 0.5
            out.confidence = exp(-out.radius / CONFIDENCE_SCALE).toFloat()
        } else {
            out.radius = error * ticks.toDouble() / BACKTEST_HORIZONS[b]
            out.confidence = exp(-out.radius / CONFIDENCE_SCALE).toFloat()
        }
    }

    /** Where [entity] will be in [ticks] ticks, written into [out] as x/y/z. */
    fun predict(
        entity: Entity,
        ticks: Int,
        out: DoubleArray,
    ) {
        predictInto(entity, ticks, scratch)
        out[0] = scratch.x
        out[1] = scratch.y
        out[2] = scratch.z
    }

    private val scratch = MotionPrediction()

    private fun prune() {
        val iterator = tracks.int2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            if (tickCounter - iterator.next().value.seenTick > STALE_TICKS) iterator.remove()
        }
    }

    fun forget(entity: Entity) {
        tracks.remove(entity.id)
    }

    override fun onReset(reason: ResetReason) {
        tracks.clear()
        livingBuffer.clear()
    }
}
