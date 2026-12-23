package dev.delicate.util.player

import dev.delicate.util.BaritoneBridge
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** The level stretch of Baritone's path ahead, and the hold that keeps Baritone off the controls. */
class BaritoneRoute {
    private val hold = BaritoneBridge.Hold()
    private var holding = false
    private var savedLookahead: Int? = null

    private var cached: BaritoneBridge.PlannedPath? = null
    private var coastTicks = 0

    /** False while Baritone is between paths, recalculating. */
    var live = false
        private set

    /** The level run of path from the player on, or null when Baritone has no path or the player is off it. */
    fun course(player: LocalPlayer): BounceCourse? {
        val planned = BaritoneBridge.plannedPath()
        live = planned != null
        val route =
            if (planned != null) {
                cached = planned
                coastTicks = 0
                planned
            } else {
                // A cancelled segment is recalculated from here within a few ticks; fly on the one we had.
                cached?.takeIf { holding && ++coastTicks <= MAX_COAST_TICKS } ?: return null
            }

        val path = route.positions
        val start = nearest(player, path)
        if (start < 0) return null

        val feet = feetIndex(player, path, start)
        val syncSafe = live && feet >= 0 && landsOnPath(route, feet)
        val last = path.last()
        val remaining = sqrt(Mth.square(last.x + 0.5 - player.x) + Mth.square(last.z + 0.5 - player.z))

        // One block back, so the player always projects inside the course.
        val first = if (start > 0 && steps(path[start - 1], path[start])) start - 1 else start
        val end = min(flatRunEnd(path, start), first + MAX_POINTS)
        if (end <= first) return null

        val xs = DoubleArray(end - first + 1) { path[first + it].x + 0.5 }
        val zs = DoubleArray(end - first + 1) { path[first + it].z + 0.5 }
        val lagging = live && start - route.executorIndex > MAX_LAG
        return BounceCourse(xs, zs, syncSafe, remaining, live, lagging)
    }

    /** Pauses Baritone, or with [pause] false lets it run this tick to track the player and plan ahead. */
    fun hold(pause: Boolean): Boolean {
        hold.pause = pause
        if (holding) return true
        if (!BaritoneBridge.hold(hold)) return false

        holding = true
        savedLookahead = BaritoneBridge.getSetting<Int>(LOOKAHEAD)
        BaritoneBridge.setSetting(LOOKAHEAD, PLAN_AHEAD_TICKS)
        return true
    }

    /** This tick's own sprint and rotation, which win over Baritone's on the ticks it runs. */
    fun guard(
        player: LocalPlayer,
        sprint: Boolean,
    ) {
        hold.sprint = sprint
        hold.yaw = RotationManager.cameraYaw(player)
        hold.pitch = RotationManager.cameraPitch(player)
        hold.tick = player.tickCount
    }

    fun release() {
        cached = null
        coastTicks = 0
        if (!holding) return
        holding = false
        BaritoneBridge.hold(null)

        val saved = savedLookahead ?: return
        savedLookahead = null
        // A `#set` made meanwhile wins.
        if (BaritoneBridge.getSetting<Int>(LOOKAHEAD) == PLAN_AHEAD_TICKS) BaritoneBridge.setSetting(LOOKAHEAD, saved)
    }

    /** Whether Baritone's executor, catching up from [BaritoneBridge.PlannedPath.executorIndex] to the feet at [feet], keeps its path. */
    private fun landsOnPath(
        route: BaritoneBridge.PlannedPath,
        feet: Int,
    ): Boolean {
        val executor = route.executorIndex
        if (feet >= route.currentSize) return false
        if (feet <= executor + 1 || feet == executor + 3) return true
        if (BaritoneBridge.getSetting<Boolean>("overshootTraverse") == false) return false

        val landing = if (feet == executor + 2) executor else feet - 2
        val path = route.positions
        val a = path[landing]
        val b = path[landing + 1]
        val c = path[landing + 2]
        val stepX = b.x - a.x
        val stepZ = b.z - a.z
        return a.y == b.y && b.y == c.y && abs(stepX) + abs(stepZ) == 1 && c.x - b.x == stepX && c.z - b.z == stepZ
    }

    /** Index of the path block nearest the player, from standing on it to a hop above it; later blocks win ties. */
    private fun nearest(
        player: LocalPlayer,
        path: List<BlockPos>,
    ): Int {
        var best = -1
        var bestSq = MAX_OFF_PATH * MAX_OFF_PATH
        for (i in path.indices) {
            val pos = path[i]
            val rise = player.y - pos.y
            if (rise < -STEP_BELOW || rise > HOP_ABOVE) continue

            val dx = pos.x + 0.5 - player.x
            val dz = pos.z + 0.5 - player.z
            val sq = dx * dx + dz * dz
            if (sq <= bestSq) {
                bestSq = sq
                best = i
            }
        }
        return best
    }

    /** The path index of Baritone's own feet block, or -1 off the path. */
    private fun feetIndex(
        player: LocalPlayer,
        path: List<BlockPos>,
        near: Int,
    ): Int {
        val x = Mth.floor(player.x)
        val y = Mth.floor(player.y + FEET_OFFSET)
        val z = Mth.floor(player.z)
        for (i in max(0, near - 2)..min(path.lastIndex, near + 2)) {
            val pos = path[i]
            if (pos.x == x && pos.y == y && pos.z == z) return i
        }
        return -1
    }

    /** Last index of the level run from [start]: it ends at a climb or a drop. */
    private fun flatRunEnd(
        path: List<BlockPos>,
        start: Int,
    ): Int {
        val y = path[start].y
        var end = start
        while (end + 1 < path.size && path[end + 1].y == y && steps(path[end], path[end + 1])) end++
        return end
    }

    /** A level move: block to block, or a straight parkour jump the glider flies over. No climbs or drops. */
    private fun steps(
        a: BlockPos,
        b: BlockPos,
    ): Boolean {
        if (a.y != b.y) return false
        val dx = abs(b.x - a.x)
        val dz = abs(b.z - a.z)
        return (dx <= 1 && dz <= 1) || (min(dx, dz) == 0 && max(dx, dz) <= MAX_PARKOUR)
    }

    private companion object {
        const val LOOKAHEAD = "planningTickLookahead"

        /** Plans the next segment as soon as one is being flown, not 150 walking ticks before its end. */
        const val PLAN_AHEAD_TICKS = 1000

        /** A recalculation on open ground takes a tick or two; long ones fall back to braking. */
        const val MAX_COAST_TICKS = 20

        /** A turn rounded at speed cuts a few blocks inside the path; the planner checks the ground it flies over. */
        const val MAX_OFF_PATH = 6.0
        const val STEP_BELOW = 0.5
        const val HOP_ABOVE = 2.0
        const val FEET_OFFSET = 0.1251

        /** Path blocks Baritone's executor may trail the player by; past it, resuming would start in unloaded chunks. */
        const val MAX_LAG = 24

        /** Baritone's longest parkour jump. */
        const val MAX_PARKOUR = 4

        /** About 160 blocks of path, past the planner's longest flight. */
        const val MAX_POINTS = 160
    }
}
