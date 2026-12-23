package dev.delicate.module.modules.movement

import dev.delicate.command.CommandManager
import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.ChunkLoadEvent
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.NewChunks
import dev.delicate.util.player.FlightClearance
import dev.delicate.util.waypoint.WaypointManager
import dev.delicate.util.world.ChunkAge
import dev.delicate.util.world.TrailMath
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.level.Level
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.phys.Vec3
import java.util.function.LongPredicate
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Follows a chunk trail: a band of old land through new land, as judged by NewChunks. Steers at the middle of the band
 * a few chunks ahead and takes the branch nearer your heading where it splits. Where the trail ends it drops a waypoint
 * and stops. Branch and end logic ported from TT's trail-follower (MIT, trime).
 */
class TrailFollower :
    Module(
        name = "TrailFollower",
        description = "Follows a chunk trail through the Nether and marks where it ends",
        category = Category.MOVEMENT,
    ) {
    val movement =
        enum(
            "Movement",
            listOf(MOVE_AUTO, MOVE_STEER, MOVE_FORWARD),
            0,
            "Auto flies ElytraFly's Control or Packet glide along the trail, and otherwise turns you, which is all its " +
                "Firework and Pitch40 glides need; on Grim it also holds forward. Steer only turns you. Steer + Forward " +
                "also holds forward, to walk or fly by hand. Hold back to take over",
        )
    val searchAngle =
        int("Search Angle", "How far either side of your heading to look for the trail, in degrees. Face along it first", 60, 10, 150)
    val turnSpeed = float("Turn Speed", "Most degrees to turn a tick. Lower is smoother; too low misses sharp bends", 3f, 0.5f, 15f)
    val altitude = int("Altitude", "Auto on ElytraFly's Control or Packet glide: the height to hold. 0 holds the one you start at", 0, 0, 320)
    val waypoint = bool("Waypoint", "Drop a waypoint where the trail stops in new land", true)
    val giveUp = int("Give Up After", "Seconds with no trail ahead, once the land ahead has loaded, before stopping", 20, 3, 120)

    /** What NewChunks said of the chunks around you, kept here so a look ahead does not walk all its saved chunks. */
    private val newChunks = LongOpenHashSet()
    private val oldChunks = LongOpenHashSet()

    /** This update's old land round you and ahead, what of it is joined to where you are, and the window ahead by bearing. */
    private val band = LongOpenHashSet()
    private val joined = LongOpenHashSet()
    private val queue = LongArrayFIFOQueue()
    private val window = LongArrayList()
    private val windowBins = IntArrayList()
    private val binCounts = IntArray(MAX_BINS)

    /** Where the heading is aimed, in chunk space. */
    private var aimX = 0.0
    private var aimZ = 0.0

    /** Unit vector of where we are going, in chunk space (x east, z south). */
    private var headX = 0.0
    private var headZ = 1.0

    /** The yaw we turn and fly along, stepped toward the heading at Turn Speed. */
    private var flyYaw = 0f
    private var cruiseY = 0.0

    private var ticks = 0
    private var lostTicks = 0
    private var onTrailTicks = 0
    private var blockedTicks = 0

    /** Keeps the glide out of blocks and liquids ahead, turning round what is in the way (the chase's look-ahead). */
    private val clearance = FlightClearance()

    /** Sharp turns taken since last on the trail, so a tangle can't spin us forever. */
    private var turnsTaken = 0
    private var onTrail = false
    private var lastTrailX = 0
    private var lastTrailZ = 0
    private var haveLastTrail = false

    /** This tick ElytraFly flies the move we lend it; the view is then left to you. */
    private var steering = false

    /** Back is held this tick: you are flying. */
    private var takeOver = false

    /** Ticks spent waiting for the land ahead to load, which a dead connection could make endless. */
    private var waitTicks = 0

    /** Sharp turns taken onto a branch since this was turned on. */
    var branchTurns = 0
        private set

    override val info: String?
        get() =
            when {
                onTrail -> "following"
                lostTicks > 0 -> "searching"
                else -> null
            }

    override fun onEnable() {
        val player = mc.player
        val level = mc.level
        if (player == null || level == null) {
            disable()
            return
        }
        if (level.dimension() != Level.NETHER) {
            CommandManager.chat("§5[TrailFollower] §rworks in the Nether, where the trail's chunks load. TrailFinder marks trails anywhere")
            disable()
            return
        }

        reset(player)
        val chunks = ModuleManager.get<NewChunks>()
        if (chunks != null && !chunks.enabled) {
            chunks.enable()
            CommandManager.chat("§5[TrailFollower] §rturned NewChunks on: the trail is read from what it marks")
        }
        // What NewChunks already knows round here; chunks loaded long ago are not judged again, as edits since dirty them.
        chunks?.copyAround(player.blockX shr 4, player.blockZ shr 4, reach() + PRUNE_MARGIN, newChunks, oldChunks)

        // After NewChunks, so its verdict on the chunk is in.
        onEvent<ChunkLoadEvent>(EventBus.Priority.LOW) { event -> classify(event.chunk) }

        // Ahead of ElytraFly, which takes this tick's input in its own handler: what we hold has to be there by then.
        onEvent<MovementInputEvent>(EventBus.Priority.HIGH) { event ->
            val me = mc.player ?: return@onEvent
            steering = false
            // Holding back hands the flight, and the view, to you.
            takeOver = event.forward < 0f
            if (takeOver) return@onEvent
            when (movement.current) {
                MOVE_FORWARD -> event.forward = 1f

                MOVE_AUTO -> {
                    steering = steerElytra(me)
                    // Grim's glide holds still without forward input (its Hover), so hold forward for it.
                    if (!steering && me.isFallFlying && flyingGrim()) event.forward = 1f
                }
            }
        }

        onEvent<TickEvent> { event ->
            val me = event.mc.player ?: return@onEvent
            if (event.mc.level?.dimension() != Level.NETHER) {
                CommandManager.chat("§5[TrailFollower] §rleft the Nether, so it is off")
                disable()
                return@onEvent
            }

            if (++ticks % UPDATE_TICKS == 0) {
                update(me)
                if (!enabled) return@onEvent
            }
            if (ticks % PRUNE_TICKS == 0) prune(me)

            if (takeOver) return@onEvent
            // Turn a little each tick, after the tick, so the next one moves and sends this yaw. While ElytraFly flies
            // our move the view is yours.
            val target = headingYaw()
            if (steering) {
                flyYaw = turnToward(flyYaw, target)
            } else {
                // Round something in the way the glide turns as hard as it can; otherwise at Turn Speed.
                val clear = clearYaw(me, target)
                me.yRot = turnToward(me.yRot, clear, if (clear == target) turnSpeed.value else turnSpeed.value * BLOCKED_TURN)
                flyYaw = me.yRot
            }
        }
    }

    /**
     * The yaw to turn to in modes that fly where you look: [target], or FlightClearance's way round an obstacle at this
     * height. Those modes hold their own height, so it only turns.
     */
    private fun clearYaw(
        player: LocalPlayer,
        target: Float,
    ): Float {
        if (!player.isFallFlying) return target
        val speed = player.deltaMovement.horizontalDistance().coerceAtLeast(MIN_CLEAR_SPEED)
        val yaw = Math.toRadians(target.toDouble())
        val move = Vec3(-sin(yaw) * speed, 0.0, cos(yaw) * speed)
        val steered = clearance.steer(player, move, speed, 0.0, speed * TURN_AHEAD_TICKS)
        if (steered === move || steered.horizontalDistanceSqr() < STOPPED_SQ) return target
        return Math.toDegrees(atan2(-steered.x, steered.z)).toFloat()
    }

    /** Whether ElytraFly flies its Grim glide, which only moves while forward is held. */
    private fun flyingGrim(): Boolean = ModuleManager.get<ElytraFly>()?.let { it.enabled && it.mode.current == ELYTRA_GRIM } == true

    private fun turnToward(
        yaw: Float,
        target: Float,
        rate: Float = turnSpeed.value,
    ): Float = yaw + Mth.wrapDegrees(target - yaw).coerceIn(-rate, rate)

    private fun reset(player: LocalPlayer) {
        newChunks.clear()
        oldChunks.clear()
        flyYaw = player.yRot
        val yaw = Math.toRadians(player.yRot.toDouble())
        headX = -sin(yaw)
        headZ = cos(yaw)
        cruiseY = if (altitude.value > 0) altitude.value.toDouble() else player.y
        ticks = 0
        lostTicks = 0
        onTrailTicks = 0
        blockedTicks = 0
        clearance.reset()
        waitTicks = 0
        branchTurns = 0
        turnsTaken = 0
        onTrail = false
        haveLastTrail = false
        steering = false
        takeOver = false
    }

    /** Keeps NewChunks' verdict on an arriving chunk, judging the palette itself only when NewChunks has none. */
    private fun classify(chunk: LevelChunk) {
        if (chunk.level.dimension() != Level.NETHER) return
        val x = chunk.pos.x
        val z = chunk.pos.z
        val key = TrailMath.key(x, z)
        val tracker = ModuleManager.get<NewChunks>()
        val state =
            when (tracker?.state(x, z) ?: NewChunks.STATE_UNSEEN) {
                NewChunks.STATE_NEW -> ChunkAge.NEW

                // Old only because the server made it round you on an earlier pass: your own edge, not a trail.
                NewChunks.STATE_OLD -> if (tracker!!.isOwnEdge(x, z)) ChunkAge.UNKNOWN else ChunkAge.OLD

                else -> runCatching { ChunkAge.judge(chunk) }.getOrDefault(ChunkAge.UNKNOWN)
            }
        when (state) {
            ChunkAge.NEW -> {
                newChunks.add(key)
                oldChunks.remove(key)
            }

            // A chunk first seen new stays new: a resend later can look older than it is.
            ChunkAge.OLD -> if (!newChunks.contains(key)) oldChunks.add(key)
        }
    }

    /**
     * Steers at the middle of the old land a few chunks ahead that is joined to the land you are over. The middle keeps
     * to the line through bends, where the thin trail chunks would cut the corner.
     */
    private fun update(player: LocalPlayer) {
        val px = player.x / 16.0
        val pz = player.z / 16.0
        val cone = searchAngle.value.toDouble()
        val found = aim(px, pz, cone) || (cone < WIDE_DEGREES && aim(px, pz, WIDE_DEGREES))
        if (!found) {
            lost(player)
            return
        }

        val ax = aimX - px
        val az = aimZ - pz
        val aimDist = hypot(ax, az)
        if (aimDist > MIN_AIM) {
            headX = headX * (1 - AIM_EASE) + ax / aimDist * AIM_EASE
            headZ = headZ * (1 - AIM_EASE) + az / aimDist * AIM_EASE
            val h = hypot(headX, headZ)
            headX /= h
            headZ /= h
        }

        haveLastTrail = true
        lostTicks = 0
        waitTicks = 0
        if (onTrailTicks >= 40) turnsTaken = 0
        onTrailTicks += UPDATE_TICKS
        if (!onTrail && onTrailTicks >= 20) {
            onTrail = true
            CommandManager.chat("§5[TrailFollower] §ron the trail")
        }
    }

    /**
     * Finds where to aim within [coneDegrees] of the heading: old chunks [WINDOW_NEAR] to [WINDOW_FAR] ahead, split by
     * bearing into branches. Sets [aimX], [aimZ] to the chosen branch's middle and [lastTrailX], [lastTrailZ] to its
     * farthest trail chunk. False when no trail lies ahead.
     */
    private fun aim(
        px: Double,
        pz: Double,
        coneDegrees: Double,
    ): Boolean {
        val reach = reach()
        val minCos = cos(Math.toRadians(coneDegrees))
        band.clear()
        var nearest = NONE
        var nearestDist = Double.MAX_VALUE
        val chunks = oldChunks.iterator()
        while (chunks.hasNext()) {
            val key = chunks.nextLong()
            val dx = TrailMath.x(key) + 0.5 - px
            val dz = TrailMath.z(key) + 0.5 - pz
            val dist = hypot(dx, dz)
            if (dist > reach) continue
            if (dist > BESIDE && dx * headX + dz * headZ < dist * minCos) continue
            band.add(key)
            if (dist < nearestDist) {
                nearestDist = dist
                nearest = key
            }
        }
        if (nearest == NONE || nearestDist > START_REACH) return false

        // The old land joined to where you are, so another trail or region nearby does not pull you over to it.
        joined.clear()
        queue.clear()
        joined.add(nearest)
        queue.enqueue(nearest)
        while (!queue.isEmpty) {
            val key = queue.dequeueLong()
            val x = TrailMath.x(key)
            val z = TrailMath.z(key)
            for (i in -1..1) {
                for (j in -1..1) {
                    val next = TrailMath.key(x + i, z + j)
                    if (band.contains(next) && joined.add(next)) queue.enqueue(next)
                }
            }
        }

        // The window ahead, by bearing.
        val half = (coneDegrees / BIN_DEGREES).toInt() + 1
        val bins = 2 * half + 1
        binCounts.fill(0, 0, bins)
        window.clear()
        windowBins.clear()
        val ahead = joined.iterator()
        while (ahead.hasNext()) {
            val key = ahead.nextLong()
            val dx = TrailMath.x(key) + 0.5 - px
            val dz = TrailMath.z(key) + 0.5 - pz
            val forward = dx * headX + dz * headZ
            if (forward < WINDOW_NEAR || hypot(dx, dz) > WINDOW_FAR) continue
            val angle = Math.toDegrees(atan2(headX * dz - headZ * dx, forward))
            val bin = ((angle / BIN_DEGREES).roundToInt() + half).coerceIn(0, bins - 1)
            window.add(key)
            windowBins.add(bin)
            binCounts[bin]++
        }
        if (window.isEmpty) return false

        // Branches: runs of bearings with land in them, a gap of FORK_GAP_BINS or more between them.
        var first = 0
        var last = bins - 1
        var best = -1.0
        var runStart = -1
        var runEnd = -1
        var runCount = 0
        var gap = FORK_GAP_BINS
        var branches = 0
        for (i in 0..bins) {
            val filled = i < bins && binCounts[i] > 0
            if (filled && gap < FORK_GAP_BINS && runStart >= 0) {
                runEnd = i
                runCount += binCounts[i]
                gap = 0
                continue
            }
            if (!filled && i < bins) {
                gap++
                continue
            }
            // A run ends here (a new one starts, or the bearings run out).
            if (runStart >= 0 && runCount >= FORK_SHARE * window.size) {
                branches++
                val centre = (runStart + runEnd) / 2.0
                val score = runCount * (1.0 - 0.4 * abs(centre - half) / half)
                if (score > best) {
                    best = score
                    first = runStart
                    last = runEnd
                }
            }
            if (filled) {
                runStart = i
                runEnd = i
                runCount = binCounts[i]
                gap = 0
            }
        }
        if (branches < 2) {
            first = 0
            last = bins - 1
        }

        var sumX = 0.0
        var sumZ = 0.0
        var count = 0
        var thin = 0
        var tip = NONE
        var tipForward = -Double.MAX_VALUE
        for (i in 0 until window.size) {
            val bin = windowBins.getInt(i)
            if (bin < first || bin > last) continue
            val key = window.getLong(i)
            val cx = TrailMath.x(key)
            val cz = TrailMath.z(key)
            sumX += cx + 0.5
            sumZ += cz + 0.5
            count++
            // On a trail already, unloaded land beside a chunk ahead does not count against it, or a low view distance
            // would lose the trail at every bend.
            val trail = if (onTrail) TrailMath.isThinSoFar(cx, cz, newChunks, oldChunks) else TrailMath.isThin(cx, cz, newChunks)
            if (!trail) continue
            thin++
            val forward = (cx + 0.5 - px) * headX + (cz + 0.5 - pz) * headZ
            if (forward > tipForward) {
                tipForward = forward
                tip = key
            }
        }
        // Old land with no trail chunk in it is a region, not a trail.
        if (thin < MIN_THIN) return false

        aimX = sumX / count
        aimZ = sumZ / count
        lastTrailX = TrailMath.x(tip)
        lastTrailZ = TrailMath.z(tip)
        return true
    }

    /** The yaw of the heading, in degrees. */
    private fun headingYaw(): Float = Math.toDegrees(atan2(-headX, headZ)).toFloat()

    private fun lost(player: LocalPlayer) {
        // The land ahead has not come in yet (ElytraFly's Chunk Guard holds off for it too): wait, that is not lost.
        if (!aheadLoaded(player)) {
            waitTicks += UPDATE_TICKS
            if (waitTicks >= giveUp.value * TICKS_PER_SECOND) {
                CommandManager.chat("§5[TrailFollower] §rthe land ahead never loaded. Stopping")
                disable()
            }
            return
        }
        waitTicks = 0
        // Still turning onto the heading, the trail can just be round the bend out of sight: that is not lost yet.
        if (abs(Mth.wrapDegrees(headingYaw() - flyYaw)) > SETTLED_DEGREES) return
        lostTicks += UPDATE_TICKS
        onTrailTicks = 0
        if (lostTicks >= 20) onTrail = false

        if (!haveLastTrail) {
            if (lostTicks >= giveUp.value * TICKS_PER_SECOND) {
                CommandManager.chat("§5[TrailFollower] §rno trail found ahead. Face along a trail and turn this on again")
                disable()
            }
            return
        }

        // A turn wider than the search cone looks like the trail vanishing, so check for trail chunks branching off
        // nearby. Only a branch clearly to one side counts; chunks on both sides are a wide trail's own edges.
        var branchCount = 0
        val isTrail =
            LongPredicate { k ->
                val trail = oldChunks.contains(k) && TrailMath.isThin(TrailMath.x(k), TrailMath.z(k), newChunks)
                if (trail) branchCount++
                trail
            }
        val half = TrailMath.bodyHalfWidth(lastTrailX, lastTrailZ, headX, headZ) { k -> oldChunks.contains(k) && TrailMath.isThin(TrailMath.x(k), TrailMath.z(k), newChunks) }
        val branch = TrailMath.branchDirection(lastTrailX, lastTrailZ, headX, headZ, TrailMath.BRANCH_FROM, half, isTrail)
        if (branch != null && turnsTaken < 3) {
            val bl = hypot(branch[0], branch[1])
            if (bl >= 0.6 * branchCount) {
                headX = branch[0] / bl
                headZ = branch[1] / bl
                turnsTaken++
                branchTurns++
                lostTicks = 0
                return
            }
        }

        // Past the last trail chunk, is there new land (the trail stopped) or land not loaded yet?
        val ahead = TrailMath.judgeBeyond(lastTrailX, lastTrailZ, headX, headZ, newChunks, oldChunks)
        val nx = (lastTrailX shl 4) + 8
        val nz = (lastTrailZ shl 4) + 8

        if (ahead == TrailMath.Kind.CLOSED && lostTicks >= 40) {
            CommandManager.chat("§5[TrailFollower] §rthe trail ends at Nether §f$nx§7, §f$nz §7(Overworld §f${nx * 8}§7, §f${nz * 8}§7)")
            if (waypoint.value) {
                WaypointManager.add("$FOLLOWED_NAME $nx $nz", BlockPos(nx, WAYPOINT_Y, nz), WaypointManager.NETHER, END_COLOR)
            }
            disable()
        } else if (lostTicks >= giveUp.value * TICKS_PER_SECOND) {
            CommandManager.chat("§5[TrailFollower] §rlost the trail near Nether §f$nx§7, §f$nz §7(Overworld §f${nx * 8}§7, §f${nz * 8}§7). Stopping")
            disable()
        }
    }

    /**
     * Auto on ElytraFly's Control or Packet glide: lends it this tick's move along [flyYaw] at the same height. False
     * when ElytraFly cannot be steered now, so we turn you instead.
     */
    private fun steerElytra(player: LocalPlayer): Boolean {
        val fly = ModuleManager.get<ElytraFly>() ?: return false
        val (horizontal, vertical) = fly.steerLimits(player) ?: return false
        val yaw = Math.toRadians(flyYaw.toDouble())
        // Turned off the heading, as through a bend: slow down so the turn stays tight round it.
        val off = abs(Mth.wrapDegrees(headingYaw() - flyYaw)).coerceAtMost(TURN_SLOW_DEGREES)
        val speed = horizontal * cos(Math.toRadians(off.toDouble())).coerceAtLeast(MIN_TURN_SPEED)
        val rise = ((cruiseY - player.y) * HOLD_GAIN).coerceIn(-vertical, vertical)
        val move = clear(player, Vec3(-sin(yaw) * speed, rise, cos(yaw) * speed), horizontal, vertical)
        if (move == null) {
            if (++blockedTicks == BLOCKED_TICKS) {
                CommandManager.chat("§5[TrailFollower] §rsomething blocks the way ahead and above. Stopping; fly round it and turn this on again")
                disable()
            }
            fly.steer(Vec3.ZERO)
            return true
        }
        blockedTicks = 0
        fly.steer(move)
        return true
    }

    /**
     * [move] kept out of blocks and liquids ahead by FlightClearance, which turns round what is in the way, or null when
     * no way on stays clear.
     */
    private fun clear(
        player: LocalPlayer,
        move: Vec3,
        horizontal: Double,
        vertical: Double,
    ): Vec3? {
        val steered = clearance.steer(player, move, horizontal, vertical, horizontal * CLEAR_AHEAD_TICKS)
        return if (steered.lengthSqr() < STOPPED_SQ) null else steered
    }

    /** Whether the land two to four chunks along the heading has loaded, so its absence of trail means something. */
    private fun aheadLoaded(player: LocalPlayer): Boolean {
        val level = player.level()
        for (chunks in AHEAD_CHUNKS) {
            val x = player.x + headX * chunks * 16
            val z = player.z + headZ * chunks * 16
            // The chunk source: on the client Level.hasChunk answers yes for any chunk.
            if (!level.chunkSource.hasChunk(Mth.floor(x) shr 4, Mth.floor(z) shr 4)) return false
        }
        return true
    }

    /** Forgets chunks far behind, so a long trip doesn't grow memory without bound. */
    private fun prune(player: LocalPlayer) {
        val px = player.blockX shr 4
        val pz = player.blockZ shr 4
        val keep = reach() + PRUNE_MARGIN
        val far = LongPredicate { k -> abs(TrailMath.x(k) - px) > keep || abs(TrailMath.z(k) - pz) > keep }
        newChunks.removeIf(far)
        oldChunks.removeIf(far)
    }

    private fun reach(): Int = mc.options.effectiveRenderDistance + 1

    override fun onDisable() {
        newChunks.clear()
        oldChunks.clear()
        steering = false
        onTrail = false
        lostTicks = 0
    }

    override fun onReset(reason: ResetReason) {
        if (reason != ResetReason.RESPAWN) disable()
    }

    companion object {
        private const val MOVE_AUTO = "Auto"

        /** ElytraFly's Grim mode, by its label. */
        private const val ELYTRA_GRIM = "Grim"
        private const val MOVE_STEER = "Steer"
        private const val MOVE_FORWARD = "Steer + Forward"

        private const val UPDATE_TICKS = 4

        /** Old chunks this close round you count whatever their bearing, so the land you are over joins the land ahead. */
        private const val BESIDE = 2.0

        /** The old land nearest you must be this close, in chunks, to be on a trail at all. */
        private const val START_REACH = 3.0

        /** The stretch of old land ahead that is aimed at, in chunks ahead of you. */
        private const val WINDOW_NEAR = 2.0
        private const val WINDOW_FAR = 6.0

        /** Bearings are grouped this many degrees wide; branches need a gap of FORK_GAP_BINS groups between them. */
        private const val BIN_DEGREES = 5.0
        private const val FORK_GAP_BINS = 2

        /** Share of the window a branch needs to count as one. */
        private const val FORK_SHARE = 0.25

        /** Trail chunks the chosen land needs in it to be a trail. */
        private const val MIN_THIN = 2

        /** Past the search angle, a second look this far round either side before the trail counts as lost. */
        private const val WIDE_DEGREES = 80.0

        /** Room for a window of bearings at the widest Search Angle. */
        private const val MAX_BINS = 2 * 31 + 1

        /** Closer than this, in chunks, the aim is not worth turning for. */
        private const val MIN_AIM = 0.5

        /** Share of each update's aim the heading takes. */
        private const val AIM_EASE = 0.5

        /** Within this many degrees of the heading the flight has settled, so an empty view ahead can mean an end. */
        private const val SETTLED_DEGREES = 10f

        /** Control or Packet glide: turned this far off the heading or more, fly at the slowest share of speed. */
        private const val TURN_SLOW_DEGREES = 70f
        private const val MIN_TURN_SPEED = 0.35

        /** Key no chunk has. */
        private const val NONE = Long.MIN_VALUE
        private const val PRUNE_TICKS = 200
        private const val PRUNE_MARGIN = 16
        private const val TICKS_PER_SECOND = 20

        /** How hard the glide pulls back to the height it holds, per block off it. */
        private const val HOLD_GAIN = 0.25

        /** How far ahead the glide is checked for blocks and liquid, in ticks at its top speed. */
        private const val CLEAR_AHEAD_TICKS = 30.0

        /** The slowest the look-ahead for the glides that fly where you look assumes, in blocks a tick. */
        private const val MIN_CLEAR_SPEED = 1.0

        /** Those glides only turn, and their turn lags the view: they look twice as far ahead, and turn this much faster. */
        private const val TURN_AHEAD_TICKS = 60.0
        private const val BLOCKED_TURN = 4f

        /** A move this small means FlightClearance found no way on. */
        private const val STOPPED_SQ = 1.0e-6

        /** Five seconds blocked ahead and above. */
        private const val BLOCKED_TICKS = 100
        private val AHEAD_CHUNKS = intArrayOf(2, 4)

        /** TrailFinder keeps its own marks up to date; this one is left alone. */
        const val FOLLOWED_NAME = "Trail followed"
        private const val WAYPOINT_Y = 64
        private const val END_COLOR = 0xFF3C3C
    }
}
