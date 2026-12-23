package dev.delicate.module.modules.world

import dev.delicate.DelicateMod
import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.FrustumState
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.waypoint.Waypoint
import dev.delicate.util.waypoint.WaypointManager
import dev.delicate.util.world.TrailMath
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.world.phys.AABB
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Finds chunk trails in NewChunks' data (old chunks in a thin line with new land on both sides), draws them, and keeps
 * waypoints at their ends. The search runs off the game thread on a copy. Trail logic ported from TT (MIT, trime); see
 * [TrailMath].
 */
class TrailFinder :
    Module(
        name = "TrailFinder",
        description = "Finds chunk trails through new land in NewChunks' data and marks where they end",
        category = Category.WORLD,
    ) {
    val page = pages(PAGE_FIND, PAGE_RENDER, PAGE_WAYPOINTS)

    val range = int("Range", "How far around you to look, in chunks", 256, 16, 2048).on(page, PAGE_FIND)
    val minLength = int("Min Length", "Shortest trail kept, in chunks", 16, 4, 256).on(page, PAGE_FIND)
    val minQuality =
        int("Min Quality", "Share of the land around a trail that must be new, in percent", 50, 0, 100).on(page, PAGE_FIND)
    val refresh = int("Refresh", "Seconds between searches while NewChunks keeps finding chunks", 10, 2, 120).on(page, PAGE_FIND)
    val notify = bool("Notify", "Say in chat where a newly found trail stops in new land", true).on(page, PAGE_FIND)

    val render = bool("Render", "Draw the trails' chunks, and a pillar at each end", true).on(page, PAGE_RENDER)
    val trailColor = color("Trail Color", default = ModColor(r = 190, g = 90, b = 255, a = 90)).on(page, PAGE_RENDER) { render.value }
    val closedColor = color("Closed Color", default = ModColor(r = 255, g = 60, b = 60, a = 170)).on(page, PAGE_RENDER) { render.value }
    val openColor = color("Open Color", default = ModColor(r = 0, g = 220, b = 255, a = 150)).on(page, PAGE_RENDER) { render.value }
    val maxRender = int("Max Render", "Cap on trail chunks drawn, nearest first", 4096, 64, 32768).on(page, PAGE_RENDER) { render.value }

    val waypoints = bool("Waypoints", "Keep waypoints at the best trail ends, renewed with each search", true).on(page, PAGE_WAYPOINTS)
    val closedEnds =
        bool("Closed Ends", "Mark ends where the trail stops in new land, often a portal or a base", true)
            .on(page, PAGE_WAYPOINTS) { waypoints.value }
    val openEnds =
        bool("Open Ends", "Mark ends where the trail runs on past what you have loaded", true).on(page, PAGE_WAYPOINTS) { waypoints.value }
    val maxWaypoints =
        int("Max Waypoints", "Most trail-end waypoints kept, closed ends first, then the best", 10, 1, 50)
            .on(page, PAGE_WAYPOINTS) { waypoints.value }

    /** Bumped to drop a search in flight: on disable, a new search, or a change of world. */
    private val generation = AtomicInteger()
    private var searching = false
    private var ticks = 0
    private var lastSearchTick = Int.MIN_VALUE / 2
    private var searchedChanges = -1L
    private var searchedStore: String? = null

    /** The last search's result and the `server|dimension` it was made in. */
    private var found: TrailMath.Found? = null
    private var foundStore: String? = null

    /** How long the last search took, in milliseconds. */
    var lastSearchMillis = 0L
        private set

    /** Closed ends already said in chat, by waypoint name, so a refresh does not repeat them. */
    private val announced = HashSet<String>()

    private val visibleTrail = LongArrayList()
    private val sortScratch = LongArrayList()
    private var visibleStale = true
    private var refreshTicks = 0
    private var warnedOff = false

    override val info: String?
        get() {
            val result = found ?: return if (searching) "searching" else null
            return "${result.ends.count { it.kind == TrailMath.Kind.CLOSED }}/${result.ends.size}"
        }

    override fun onEnable() {
        reset()
        val chunks = ModuleManager.get<NewChunks>()
        if (chunks != null && !chunks.enabled) {
            chunks.enable()
            CommandManager.chat("§5[TrailFinder] §rturned NewChunks on: trails are found in what it marks")
        }
        if (chunks != null && !chunks.keepsOld()) {
            CommandManager.chat("§5[TrailFinder] §rNewChunks keeps no old chunks with Palette Scan off: turn it on")
        }

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            ticks++
            val newChunks = ModuleManager.get<NewChunks>() ?: return@onEvent
            if (!newChunks.enabled && !warnedOff) {
                warnedOff = true
                CommandManager.chat("§5[TrailFinder] §rNewChunks is off, so nothing new comes in")
            }
            val store = newChunks.store() ?: return@onEvent
            if (foundStore != null && foundStore != store) drop()

            val due = ticks - lastSearchTick >= refresh.value * TICKS_PER_SECOND
            if (!searching && due && (newChunks.changes != searchedChanges || store != searchedStore)) {
                search(newChunks, player.blockX shr 4, player.blockZ shr 4)
            }

            if (visibleStale || ++refreshTicks >= VISIBLE_TICKS) {
                visibleStale = false
                refreshTicks = 0
                refreshVisible(player.x, player.z)
            }
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES || !render.value) return@onEvent
            val result = found ?: return@onEvent
            val player = mc.player ?: return@onEvent
            val world = mc.level ?: return@onEvent
            val newChunks = ModuleManager.get<NewChunks>() ?: return@onEvent
            val (base, top) = newChunks.markerSpan(player, world)

            val trail = trailColor.value
            event.ctx.draw {
                for (i in 0 until visibleTrail.size) {
                    val key = visibleTrail.getLong(i)
                    val x = (TrailMath.x(key) shl 4).toDouble()
                    val z = (TrailMath.z(key) shl 4).toDouble()
                    val box = AABB(x, base, z, x + 16.0, top + TRAIL_LIFT, z + 16.0)
                    if (!FrustumState.isVisible(box)) continue
                    filledBox(box, trail)
                    outlineBox(box, trail)
                }
                for (end in result.ends) {
                    val x = (end.x shl 4) + 8.0
                    val z = (end.z shl 4) + 8.0
                    val box = AABB(x - PILLAR, base, z - PILLAR, x + PILLAR, base + PILLAR_HEIGHT, z + PILLAR)
                    if (!FrustumState.isVisible(box)) continue
                    val color = if (end.kind == TrailMath.Kind.CLOSED) closedColor.value else openColor.value
                    filledBox(box, color)
                    outlineBox(box, color, 2f)
                }
            }
        }
    }

    /** Copies the chunks around chunk [cx], [cz] here, on the client thread, and searches them on the worker. */
    private fun search(
        newChunks: NewChunks,
        cx: Int,
        cz: Int,
    ) {
        val fresh = LongOpenHashSet()
        val old = LongOpenHashSet()
        val store = newChunks.copyAround(cx, cz, range.value, fresh, old) ?: return
        searchedChanges = newChunks.changes
        searchedStore = store
        lastSearchTick = ticks
        if (old.isEmpty()) return

        val mine = generation.incrementAndGet()
        val dimension = WaypointManager.dimension()
        val radius = range.value
        val minimumLength = minLength.value.toDouble()
        val minimumQuality = minQuality.value / 100.0
        searching = true
        WORKER.execute {
            val started = System.nanoTime()
            val result =
                runCatching { TrailMath.find(fresh, old, minimumLength, minimumQuality) { generation.get() != mine } }
                    .onFailure { DelicateMod.logger.error("[TrailFinder] search failed", it) }
                    .getOrNull()
            val millis = (System.nanoTime() - started) / 1_000_000
            mc.execute {
                if (generation.get() != mine) return@execute
                searching = false
                if (result != null) accept(result, Searched(store, dimension, cx, cz, radius), millis)
            }
        }
    }

    /** Where a search looked: the world, and the square of chunks round its centre. */
    private class Searched(
        val store: String,
        val dimension: String,
        val centerX: Int,
        val centerZ: Int,
        val radius: Int,
    ) {
        fun covers(waypoint: Waypoint): Boolean = kotlin.math.abs((waypoint.x shr 4) - centerX) <= radius && kotlin.math.abs((waypoint.z shr 4) - centerZ) <= radius
    }

    /** Takes a finished search in, unless the world has changed under it. */
    private fun accept(
        result: TrailMath.Found,
        searched: Searched,
        millis: Long,
    ) {
        if (!enabled || ModuleManager.get<NewChunks>()?.store() != searched.store) return
        found = result
        foundStore = searched.store
        lastSearchMillis = millis
        visibleStale = true

        val kept = keptEnds(result.ends)
        if (waypoints.value) {
            // Closed ends found farther off are finds and stay. Open ends only say where to carry on, so ones out of
            // range go.
            val stale = { w: Waypoint ->
                w.dimension == searched.dimension && isFinderMark(w.name) && (searched.covers(w) || w.name.startsWith(OPEN_NAME))
            }
            WaypointManager.replace(stale, kept.map { waypoint(it, searched.dimension) })
        }
        if (notify.value) announce(kept, searched.dimension)
    }

    /** The ends worth a waypoint: closed ones first, each kind best first, one per chunk, within Max Waypoints. */
    private fun keptEnds(ends: List<TrailMath.End>): List<TrailMath.End> {
        val wanted =
            ends.filter { (it.kind == TrailMath.Kind.CLOSED && closedEnds.value) || (it.kind == TrailMath.Kind.OPEN && openEnds.value) }
        return wanted
            .sortedWith(compareBy<TrailMath.End> { it.kind != TrailMath.Kind.CLOSED }.thenByDescending { it.score })
            .distinctBy { TrailMath.key(it.x, it.z) }
            .take(maxWaypoints.value)
    }

    private fun waypoint(
        end: TrailMath.End,
        dimension: String,
    ): Waypoint {
        val closed = end.kind == TrailMath.Kind.CLOSED
        val x = (end.x shl 4) + 8
        val z = (end.z shl 4) + 8
        val color = if (closed) closedColor.value.rgb else openColor.value.rgb
        return Waypoint(markName(closed, x, z), x, WAYPOINT_Y, z, dimension, color)
    }

    private fun announce(
        kept: List<TrailMath.End>,
        dimension: String,
    ) {
        var said = 0
        for (end in kept) {
            if (end.kind != TrailMath.Kind.CLOSED) continue
            val x = (end.x shl 4) + 8
            val z = (end.z shl 4) + 8
            if (!announced.add(markName(true, x, z)) || said >= MAX_ANNOUNCED) continue
            said++
            val overworld = if (dimension == WaypointManager.NETHER) " §7(Overworld §f${x * 8}§7, §f${z * 8}§7)" else ""
            CommandManager.chat("§5[TrailFinder] §ra ${end.length.toInt()}-chunk trail stops in new land at §f$x§7, §f$z$overworld")
        }
    }

    /** Draws the trail chunks nearest you, up to Max Render. */
    private fun refreshVisible(
        px: Double,
        pz: Double,
    ) {
        visibleTrail.clear()
        val result = found ?: return
        sortScratch.clear()
        val iterator = result.trail.iterator()
        while (iterator.hasNext()) {
            val key = iterator.nextLong()
            val dx = (TrailMath.x(key) shl 4) + 8.0 - px
            val dz = (TrailMath.z(key) shl 4) + 8.0 - pz
            val distSq = (dx * dx + dz * dz).toLong().coerceIn(0L, Int.MAX_VALUE.toLong())
            sortScratch.add((distSq shl 32) or visibleTrail.size.toLong())
            visibleTrail.add(key)
        }
        if (visibleTrail.size <= maxRender.value) return

        java.util.Arrays.sort(sortScratch.elements(), 0, sortScratch.size)
        val nearest = LongArrayList(maxRender.value)
        for (i in 0 until maxRender.value) nearest.add(visibleTrail.getLong((sortScratch.getLong(i) and 0xFFFFFFFFL).toInt()))
        visibleTrail.clear()
        visibleTrail.addAll(nearest)
    }

    /** Forgets the last result, for a new world; the waypoints stay. */
    private fun drop() {
        generation.incrementAndGet()
        searching = false
        found = null
        foundStore = null
        visibleTrail.clear()
        searchedChanges = -1L
        lastSearchTick = Int.MIN_VALUE / 2
    }

    private fun reset() {
        drop()
        announced.clear()
        warnedOff = false
        ticks = 0
        visibleStale = true
    }

    override fun onDisable() = reset()

    override fun onReset(reason: ResetReason) {
        if (reason != ResetReason.RESPAWN) drop()
    }

    companion object {
        private const val PAGE_FIND = "Find"
        private const val PAGE_RENDER = "Render"
        private const val PAGE_WAYPOINTS = "Waypoints"

        private const val TICKS_PER_SECOND = 20
        private const val VISIBLE_TICKS = 20
        private const val MAX_ANNOUNCED = 3

        /** Trail boxes stand this much above NewChunks' markers, so they read on top of them. */
        private const val TRAIL_LIFT = 0.25
        private const val PILLAR = 2.0
        private const val PILLAR_HEIGHT = 64.0
        private const val WAYPOINT_Y = 64

        private const val CLOSED_NAME = "Trail end"
        private const val OPEN_NAME = "Trail open"

        /** The waypoint names this module keeps up to date: closed and open ends, never TrailFollower's. */
        private val FINDER_MARK = Regex("^(Trail end|Trail open) -?\\d+ -?\\d+$")

        fun markName(
            closed: Boolean,
            x: Int,
            z: Int,
        ): String = "${if (closed) CLOSED_NAME else OPEN_NAME} $x $z"

        fun isFinderMark(name: String): Boolean = FINDER_MARK.matches(name)

        /** One low-priority thread for every search, so a search never holds the game up. */
        private val WORKER =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "delicate-trails").apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY
                }
            }
    }
}
