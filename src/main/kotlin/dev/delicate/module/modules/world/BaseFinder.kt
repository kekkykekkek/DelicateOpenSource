package dev.delicate.module.modules.world

import dev.delicate.command.CommandManager
import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.BaseFoundEvent
import dev.delicate.event.events.BlockUpdateEvent
import dev.delicate.event.events.ChunkLoadEvent
import dev.delicate.event.events.ChunkUnloadEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.IntSetting
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.RenderPhase
import dev.delicate.util.ServerQueue
import dev.delicate.util.waypoint.WaypointManager
import dev.delicate.util.world.ServerStorage
import dev.delicate.util.world.basefinder.Area
import dev.delicate.util.world.basefinder.BaseAreas
import dev.delicate.util.world.basefinder.BaseRender
import dev.delicate.util.world.basefinder.BaseScanner
import dev.delicate.util.world.basefinder.BaseScore
import dev.delicate.util.world.basefinder.BaseStore
import dev.delicate.util.world.basefinder.BlockScan
import dev.delicate.util.world.basefinder.Clue
import dev.delicate.util.world.basefinder.ClueWeights
import dev.delicate.util.world.basefinder.EntityScan
import dev.delicate.util.world.basefinder.Place
import dev.delicate.util.world.basefinder.SavedBases
import dev.delicate.util.world.basefinder.ScanStats
import dev.delicate.util.world.basefinder.ShownArea
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.SpawnerBlockEntity
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Scores the chunks the server sends for signs of players and marks the areas that add up to a base, with a box, chat
 * alert, waypoint and webhook alert. Bases are kept per server.
 *
 * The clues and their weights are in [Clue]; scoring is in [BaseScore]. Chunks are read from a budgeted queue drained
 * each tick, so a burst of loading chunks never costs a frame.
 */
class BaseFinder :
    Module(
        name = "BaseFinder",
        description = "Scores loaded chunks for signs of players and marks the likely bases, with alerts and waypoints",
        category = Category.WORLD,
    ) {
    val page = pages(PAGE_GENERAL, PAGE_BLOCKS, PAGE_WORLD, PAGE_ENTITIES, PAGE_ALERTS)

    private val minScore =
        int(
            "Min Score",
            "Points an area needs to count as a base. Each clue's points are set on the Blocks, World and Entities pages",
            10,
            1,
            200,
        ).on(page, PAGE_GENERAL)
    private val minProof =
        int(
            "Min Proof",
            "Of those points, how many must come from clues the world never makes, like shulker boxes, written signs or " +
                "item frames. Beds, brewing stands, wall banners, trial-chamber hoppers, crowds and dug pockets only add on top",
            5,
            1,
            100,
        ).on(page, PAGE_GENERAL)
    private val mergeDistance =
        int("Merge Distance", "Clues within this many blocks of each other are one area", 48, 16, 256).on(page, PAGE_GENERAL)
    private val skipSpawn =
        int(
            "Skip Spawn",
            "Ignore everything within this many blocks of 0, 0 (an eighth of it in the Nether), where everyone builds. " +
                "0 scans spawn too",
            2000,
            0,
            30000,
        ).on(page, PAGE_GENERAL)
    private val skipHighways =
        bool(
            "Skip Highways",
            "Ignore the strips along the axes and diagonals, where travellers leave portals, signs and blocks",
            true,
        ).on(page, PAGE_GENERAL)
    private val highwayWidth =
        int("Highway Width", "How many blocks either side of a highway's line are ignored", 24, 4, 128)
            .on(page, PAGE_GENERAL) { skipHighways.value }

    private val skyHeight =
        int(
            "Sky Height",
            "Overworld blocks at or above this height count as Sky Blocks. Generated terrain stops near 256",
            280,
            200,
            320,
        ).on(page, PAGE_WORLD)
    private val crowdSize =
        int(
            "Crowd Size",
            "How many animals, villagers, minecarts, boats or armor stands in one chunk make a crowd",
            16,
            4,
            100,
        ).on(page, PAGE_ENTITIES)

    private val weightSettings: List<IntSetting> =
        Clue.entries.map { clue ->
            int(clue.label, "${clue.help}. Counts up to ${clue.cap} in one area; 0 turns it off", clue.weight, 0, 20)
                .on(page, pageOf(clue))
        }

    private val chatAlert = bool("Chat Alert", "Say in chat where each new base is and what gave it away", true).on(page, PAGE_ALERTS)
    private val sound = bool("Sound", "Play a ping with each new base", true).on(page, PAGE_ALERTS)
    private val waypoints = bool("Waypoints", "Add a waypoint at each new base, named Base and its number", true).on(page, PAGE_ALERTS)
    private val boxes = bool("Boxes", "Draw a box round each base", true).on(page, PAGE_ALERTS)
    private val labels = bool("Labels", "Show each base's number, score and clues over it", true).on(page, PAGE_ALERTS)
    private val candidates =
        bool("Candidates", "Also show areas with clues that have not reached Min Score, dimmed", false).on(page, PAGE_ALERTS)
    private val baseColor = color("Color", "The colour of base boxes and labels", ModColor(255, 85, 85, 255)).on(page, PAGE_ALERTS)
    private val range = int("Range", "How far away boxes and labels are drawn", 1024, 64, 8192).on(page, PAGE_ALERTS)

    private val areas = BaseAreas()
    private val scanner = BaseScanner()
    private val entityScan = EntityScan()
    private val render = BaseRender()
    private val scratch = BlockScan()

    /** Time spent reading each chunk, for `.bases stats`. */
    val stats = ScanStats()

    /** Reads that took over 5 ms. */
    var slowReads = 0
        private set

    /** The server whose bases are loaded; kept, as [ServerStorage.key] reads "unknown" once disconnected. */
    private var server: String? = null

    /** Spawners and trial spawners you went near: their timers and states say nothing about anyone else. */
    private val near = LongOpenHashSet()

    private val queue = LongArrayList()
    private val queued = LongOpenHashSet()
    private var queueIndex = 0

    /** Per loaded chunk: spawners whose timer had moved when it arrived, and every spawner in it. */
    private val usedSpawners = Long2ObjectOpenHashMap<LongArrayList>()
    private val spawners = Long2ObjectOpenHashMap<LongArrayList>()

    /** Chunks whose last scan left a border clue waiting, with the neighbours it waits for. */
    private val waiting = Long2ObjectOpenHashMap<LongOpenHashSet>()

    /** Chunks a block change asked to read again, with the tick they are due. */
    private val rescanAt = Long2IntOpenHashMap()

    private var tick = 0
    private var dirty = false
    private var lastSave = 0
    private var cachedWeights: ClueWeights? = null
    private var weighAgain = false
    private var shown: List<ShownArea> = emptyList()
    private var shownStale = true

    override fun onRegister() {
        watch(*weightSettings.toTypedArray(), minScore, minProof) {
            cachedWeights = null
            weighAgain = true
            shownStale = true
        }
        watch(candidates, baseColor) { shownStale = true }
    }

    override fun onEnable() {
        server = null
        ensureServer()

        onEvent<ChunkLoadEvent> { event -> onChunkLoad(event.chunk) }
        onEvent<ChunkUnloadEvent> { event -> forget(key(event.chunk)) }
        onEvent<BlockUpdateEvent> { event -> onBlockUpdate(event.pos, event.state) }
        onEvent<TickEvent> { onTick() }
        onEvent<RenderWorldEvent> { event ->
            if (event.phase == RenderPhase.AFTER_ENTITIES && boxes.value) render.boxes(event, shown, range.value.toDouble())
        }
        onEvent<RenderHudEvent> { event -> if (labels.value) render.labels(event.context, shown, range.value.toDouble(), 1f) }

        rescanLoaded()
    }

    override fun onDisable() {
        saveNow()
        clearScans()
        shown = emptyList()
    }

    override fun onReset(reason: ResetReason) {
        if (!enabled) return
        when (reason) {
            ResetReason.WORLD_CHANGE -> {
                saveNow()
                clearScans()
                entityScan.reset()
                shownStale = true
                rescanLoaded()
            }

            ResetReason.DISCONNECT -> {
                saveNow()
                clearScans()
                entityScan.reset()
                areas.clear()
                near.clear()
                server = null
                shown = emptyList()
            }

            ResetReason.RESPAWN -> {}
        }
    }

    // ---- chunks ----

    private fun key(chunk: LevelChunk) = BaseAreas.key(chunk.pos.x, chunk.pos.z)

    private fun onChunkLoad(chunk: LevelChunk) {
        if (ServerQueue.inQueue) return
        val key = key(chunk)
        if (waiting.isNotEmpty()) {
            val iterator = waiting.long2ObjectEntrySet().fastIterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value.contains(key)) enqueue(entry.longKey)
            }
        }
        if (skipped(chunk.pos.x, chunk.pos.z, Place.of(chunk.level))) return
        readSpawners(chunk)
        enqueue(key)
    }

    /**
     * A spawner's timer sits at 20 until a player comes within 16 blocks, then resets to 200-800 after each spawn. Read
     * as the chunk arrives, before the client winds it down on its own.
     */
    private fun readSpawners(chunk: LevelChunk) {
        val key = key(chunk)
        val player = mc.player
        var all: LongArrayList? = null
        var used: LongArrayList? = null
        for ((pos, be) in chunk.blockEntities) {
            if (be !is SpawnerBlockEntity && be !is TrialSpawnerBlockEntity) continue
            val packed = pos.asLong()
            (all ?: LongArrayList().also { all = it }).add(packed)
            if (player != null && player.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) < NEAR_REACH * NEAR_REACH) {
                if (near.add(packed)) dirty = true
                continue
            }
            if (be is SpawnerBlockEntity && be.spawner.spawnDelay != IDLE_DELAY && !near.contains(packed)) {
                (used ?: LongArrayList().also { used = it }).add(packed)
            }
        }
        val found = all
        if (found != null) spawners.put(key, found) else spawners.remove(key)
        val moved = used
        if (moved != null) usedSpawners.put(key, moved) else usedSpawners.remove(key)
    }

    private fun onBlockUpdate(
        pos: BlockPos,
        state: BlockState,
    ) {
        val level = mc.level ?: return
        val player = mc.player ?: return
        // What changes right next to you is most likely your own doing.
        if (player.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) < OWN_REACH * OWN_REACH) return
        val cx = pos.x shr 4
        val cz = pos.z shr 4
        if (skipped(cx, cz, Place.of(level))) return
        // Leaves, crops, grass and water change all the time; only a change that can make or take away a clue counts.
        val place = Place.of(level)
        val high = (place == Place.OVERWORLD && pos.y >= skyHeight.value) || (place == Place.NETHER && pos.y >= BaseScanner.NETHER_ROOF)
        val cave = state.isAir && touchesCaveAir(pos)
        val known = state.isAir && areas.record(dimension() ?: return, cx, cz) != null
        if (!high && !cave && !known && !BaseScanner.couldBeClue(state)) return
        scheduleRead(BaseAreas.key(cx, cz))
        // A pocket is counted by the chunk holding its first cave-air contact, which can be the next one over.
        if (cave) for (dx in -1..1) for (dz in -1..1) if (dx != 0 || dz != 0) scheduleRead(BaseAreas.key(cx + dx, cz + dz))
    }

    private fun scheduleRead(key: Long) {
        if (!rescanAt.containsKey(key)) rescanAt.put(key, tick + RESCAN_DELAY)
    }

    private fun touchesCaveAir(pos: BlockPos): Boolean {
        val level = mc.level ?: return false
        return Direction.entries.any { level.getBlockState(pos.relative(it)).block === Blocks.CAVE_AIR }
    }

    private fun enqueue(key: Long) {
        if (queued.add(key)) queue.add(key)
    }

    private fun forget(key: Long) {
        queued.remove(key)
        usedSpawners.remove(key)
        spawners.remove(key)
        waiting.remove(key)
        rescanAt.remove(key)
    }

    private fun clearScans() {
        queue.clear()
        queued.clear()
        queueIndex = 0
        usedSpawners.clear()
        spawners.clear()
        waiting.clear()
        rescanAt.clear()
    }

    /** Queues every loaded chunk, nearest first, as when the module is switched on mid-flight. */
    fun rescanLoaded() {
        val level = mc.level ?: return
        val player = mc.player ?: return
        val radius = mc.options.renderDistance().get() + 1
        val px = player.chunkPosition().x
        val pz = player.chunkPosition().z
        val place = Place.of(level)
        for (ring in 0..radius) {
            for (dx in -ring..ring) {
                for (dz in -ring..ring) {
                    if (maxOf(abs(dx), abs(dz)) != ring) continue
                    val chunk = level.chunkSource.getChunk(px + dx, pz + dz, ChunkStatus.FULL, false) ?: continue
                    if (skipped(chunk.pos.x, chunk.pos.z, place)) continue
                    if (!spawners.containsKey(key(chunk))) readSpawners(chunk)
                    enqueue(key(chunk))
                }
            }
        }
    }

    /** Spawn, where everyone builds, and the highways, where everyone passes, say nothing about a hidden base. */
    private fun skipped(
        cx: Int,
        cz: Int,
        place: Place,
    ): Boolean {
        val x = cx * 16L + 8
        val z = cz * 16L + 8
        val spawn = if (place == Place.NETHER) skipSpawn.value / 8L else skipSpawn.value.toLong()
        if (spawn > 0 && x * x + z * z < spawn * spawn) return true
        if (!skipHighways.value || (place != Place.OVERWORLD && place != Place.NETHER)) return false
        val width = highwayWidth.value + 8L
        val ax = abs(x)
        val az = abs(z)
        return ax <= width || az <= width || abs(ax - az) <= width * 1.415
    }

    // ---- ticking ----

    private fun onTick() {
        tick++
        ensureServer()
        if (server == null || ServerQueue.inQueue) return
        if (weighAgain) {
            weighAgain = false
            for (area in areas.all.toList()) evaluate(area)
        }
        if (!rescanAt.isEmpty()) {
            val iterator = rescanAt.long2IntEntrySet().fastIterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.intValue > tick) continue
                enqueue(entry.longKey)
                iterator.remove()
            }
        }
        drainQueue()
        if (tick % ENTITY_TICKS == 0) sampleEntities()
        if (tick % NEAR_TICKS == 0) trackNear()
        if (shownStale || tick % NEAR_TICKS == 0) rebuildShown()
        if (dirty && tick - lastSave >= SAVE_TICKS) saveNow()
    }

    /** Reads queued chunks until the time budget runs out; always at least one. */
    private fun drainQueue() {
        if (queueIndex >= queue.size) {
            if (queue.size > 0) {
                queue.clear()
                queued.clear()
            }
            queueIndex = 0
            return
        }
        val level = mc.level ?: return
        val start = System.nanoTime()
        var scanned = 0
        while (queueIndex < queue.size) {
            if (scanned > 0 && System.nanoTime() - start > SCAN_BUDGET_NANOS) break
            val key = queue.getLong(queueIndex++)
            queued.remove(key)
            val chunk = level.chunkSource.getChunk(BaseAreas.keyX(key), BaseAreas.keyZ(key), ChunkStatus.FULL, false) ?: continue
            scanChunk(chunk)
            scanned++
        }
    }

    /** Reads one chunk now and folds what it shows into its area. */
    fun scanChunk(chunk: LevelChunk) {
        val dimension = chunk.level.dimension().identifier().toString()
        val key = key(chunk)
        val started = System.nanoTime()
        scanner.scan(chunk, skyHeight.value, usedSpawners.get(key), { near.contains(it) }, scratch)
        val took = System.nanoTime() - started
        stats.add(took)
        if (took > SLOW_NANOS) slowReads++

        if (scratch.waitingFor.isEmpty()) waiting.remove(key) else waiting.put(key, LongOpenHashSet(scratch.waitingFor))
        areas.mergeChunks = ceil(mergeDistance.value / 16.0).toInt()
        val outcome =
            areas.update(dimension, chunk.pos.x, chunk.pos.z, System.currentTimeMillis()) { record ->
                record.blocks = scratch.tally.copy()
                record.blockBox.clear()
                record.blockBox.include(scratch.box)
            }
        for (gone in outcome.merged) {
            if (gone.waypoint.isNotEmpty() && gone.waypoint != outcome.area?.waypoint) dropWaypoint(gone)
        }
        outcome.area?.let { evaluate(it) }
        shownStale = true
    }

    private fun sampleEntities() {
        val level = mc.level ?: return
        val self = mc.player ?: return
        val dimension = dimension() ?: return
        val place = Place.of(level)
        val seen = entityScan.sample(level, self, tick, crowdSize.value) { cx, cz -> skipped(cx, cz, place) }
        if (seen.isEmpty()) return
        val now = System.currentTimeMillis()
        val iterator = seen.long2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val found = entry.value
            val existing = areas.record(dimension, BaseAreas.keyX(entry.longKey), BaseAreas.keyZ(entry.longKey))
            // Nothing new about this chunk: leave it alone.
            if (existing != null && existing.entities.copy().also { it.keepMost(found.tally) } == existing.entities) continue
            val outcome =
                areas.update(dimension, BaseAreas.keyX(entry.longKey), BaseAreas.keyZ(entry.longKey), now) { record ->
                    if (record.entities.keepMost(found.tally)) record.entityBox.include(found.box)
                }
            for (gone in outcome.merged) {
                if (gone.waypoint.isNotEmpty() && gone.waypoint != outcome.area?.waypoint) dropWaypoint(gone)
            }
            outcome.area?.let { evaluate(it) }
            shownStale = true
        }
    }

    /** Remembers the spawners you come near, so their timers and states never count as someone else's visit. */
    private fun trackNear() {
        val player = mc.player ?: return
        val pcx = player.chunkPosition().x
        val pcz = player.chunkPosition().z
        val iterator = spawners.long2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (abs(BaseAreas.keyX(entry.longKey) - pcx) > 2 || abs(BaseAreas.keyZ(entry.longKey) - pcz) > 2) continue
            val list = entry.value
            for (i in 0 until list.size) {
                val packed = list.getLong(i)
                val dx = BlockPos.getX(packed) + 0.5 - player.x
                val dy = BlockPos.getY(packed) + 0.5 - player.y
                val dz = BlockPos.getZ(packed) + 0.5 - player.z
                if (dx * dx + dy * dy + dz * dz < NEAR_REACH * NEAR_REACH && near.add(packed)) dirty = true
            }
        }
    }

    // ---- scoring and alerts ----

    fun weights(): ClueWeights {
        cachedWeights?.let { return it }
        val weights = ClueWeights(IntArray(Clue.COUNT) { weightSettings[it].value })
        cachedWeights = weights
        return weights
    }

    fun score(area: Area): Int = BaseScore.score(area.tally(), weights())

    private fun evaluate(area: Area) {
        val weights = weights()
        val tally = area.tally()
        val score = BaseScore.score(tally, weights)
        if (area.announced) {
            if (score > area.peakScore) {
                area.peakScore = score
                dirty = true
            }
            return
        }
        if (BaseScore.isBase(tally, weights, minScore.value, minProof.value)) announce(area, score, weights)
    }

    private fun announce(
        area: Area,
        score: Int,
        weights: ClueWeights,
    ) {
        area.announced = true
        area.announcedAt = System.currentTimeMillis()
        area.peakScore = score
        val box = area.box()
        val x = box.centerX()
        val y = box.centerY()
        val z = box.centerZ()
        val summary = BaseScore.summary(area.tally(), weights)

        if (chatAlert.value) CommandManager.chat("$TAG§rBase §f#${area.id}§r at §f$x, $y, $z§r, score §f$score§r: $summary")
        if (sound.value) mc.player?.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 0.8f, 0.9f)
        if (waypoints.value) {
            val name = "Base #${area.id}"
            WaypointManager.add(name, BlockPos(x, y, z), area.dimension, WAYPOINT_COLOR)
            area.waypoint = name
        }
        EventBus.post(BaseFoundEvent(x, y, z, area.dimension, score, summary))
        dirty = true
        shownStale = true
    }

    private fun dropWaypoint(area: Area) {
        val name = area.waypoint
        if (name.isEmpty()) return
        WaypointManager.removeAll { it.name.equals(name, ignoreCase = true) }
        area.waypoint = ""
    }

    // ---- what the command and the tests read ----

    /** Bases found on the server you are on, best first. */
    fun bases(): List<Area> = areas.all.filter { it.announced }.sortedByDescending { score(it) }

    /**
     * Reads the chunk at [cx], [cz] again and says what it holds and why, for `.bases why` and the tests. Empty when it
     * is not loaded.
     */
    fun explain(
        cx: Int,
        cz: Int,
    ): List<String> {
        val chunk = mc.level?.chunkSource?.getChunk(cx, cz, ChunkStatus.FULL, false) ?: return emptyList()
        val lines = ArrayList<String>()
        val scan = BlockScan()
        scanner.trace = lines
        try {
            scanner.scan(chunk, skyHeight.value, usedSpawners.get(key(chunk)), { near.contains(it) }, scan)
        } finally {
            scanner.trace = null
        }
        val skip = if (skipped(cx, cz, Place.of(chunk.level))) " (spawn or a highway: not scanned)" else ""
        lines.add(0, "chunk $cx, $cz$skip: ${BaseScore.summary(scan.tally, weights(), Clue.COUNT)}")
        return lines
    }

    /** Chunks still waiting to be read, queued or asked for again by a block change. */
    fun pendingScans(): Int = (queue.size - queueIndex).coerceAtLeast(0) + rescanAt.size

    fun describe(area: Area): String {
        val box = area.box()
        val score = score(area)
        val dimension = WaypointManager.dimensionName(area.dimension)
        val age = (System.currentTimeMillis() - area.announcedAt) / 3_600_000L
        return "§f#${area.id} §f${box.centerX()}, ${box.centerY()}, ${box.centerZ()} §7[$dimension] §rscore §f$score§r " +
            "(${BaseScore.summary(area.tally(), weights())}) §8${area.chunks.size} chunk${if (area.chunks.size == 1) "" else "s"}, ${age}h ago"
    }

    /** Forgets every base and candidate on this server, and the waypoints made for them. */
    fun clearAll(): Int {
        val removed = areas.all.count { it.announced }
        for (area in areas.all.toList()) dropWaypoint(area)
        areas.clear()
        dirty = true
        saveNow()
        shownStale = true
        return removed
    }

    // ---- saving ----

    private fun ensureServer() {
        val key = ServerStorage.key()
        if (key == "unknown" || key == server) return
        if (server != null) saveNow()
        areas.clear()
        near.clear()
        val saved = BaseStore.load(key)
        for (base in saved.bases) areas.restore(BaseStore.fromSaved(base))
        for (packed in saved.nearSpawners) near.add(packed)
        server = key
        dirty = false
        shownStale = true
    }

    private fun saveNow() {
        val key = server ?: return
        if (!dirty) return
        dirty = false
        lastSave = tick
        val data =
            SavedBases(
                server = key,
                bases = areas.all.filter { it.announced }.mapTo(ArrayList()) { BaseStore.toSaved(it) },
                nearSpawners = near.toLongArray(),
            )
        BaseStore.save(data)
    }

    // ---- drawing ----

    private fun dimension(): String? = mc.level?.dimension()?.identifier()?.toString()

    private fun rebuildShown() {
        shownStale = false
        val dimension = dimension() ?: return
        val weights = weights()
        val rgb = baseColor.value.rgb
        shown =
            areas.all
                .filter { it.dimension == dimension && (it.announced || (candidates.value && BaseScore.score(it.tally(), weights) > 0)) }
                .map { area ->
                    val box = area.box()
                    val score = BaseScore.score(area.tally(), weights)
                    val aabb = AABB(box.minX.toDouble(), box.minY.toDouble(), box.minZ.toDouble(), box.maxX + 1.0, box.maxY + 1.0, box.maxZ + 1.0).inflate(0.5)
                    val label =
                        if (area.announced) {
                            "Base #${area.id}  $score  ${BaseScore.summary(area.tally(), weights, 3)}"
                        } else {
                            "$score  ${BaseScore.summary(area.tally(), weights, 3)}"
                        }
                    ShownArea(area, aabb, if (area.announced) rgb else CANDIDATE_RGB, label)
                }
    }

    private companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_BLOCKS = "Blocks"
        const val PAGE_WORLD = "World"
        const val PAGE_ENTITIES = "Entities"
        const val PAGE_ALERTS = "Alerts"
        const val TAG = "§8[§5BaseFinder§8] "

        /** A spawner's timer before any player has come near. */
        const val IDLE_DELAY = 20

        /** Spawners wake for players within 16 blocks; a little more covers the moment a chunk arrives. */
        const val NEAR_REACH = 24.0

        /** Block changes this close to you are taken as yours and do not ask for a read. */
        const val OWN_REACH = 8.0

        const val RESCAN_DELAY = 40
        const val ENTITY_TICKS = 10
        const val NEAR_TICKS = 20
        const val SAVE_TICKS = 200
        const val SCAN_BUDGET_NANOS = 2_000_000L
        const val SLOW_NANOS = 5_000_000L
        const val WAYPOINT_COLOR = 0xFF5555
        const val CANDIDATE_RGB = 0x9A9AA8

        fun pageOf(clue: Clue): String = when (clue.page) {
            Clue.Page.BLOCKS -> PAGE_BLOCKS
            Clue.Page.WORLD -> PAGE_WORLD
            Clue.Page.ENTITIES -> PAGE_ENTITIES
        }
    }
}
