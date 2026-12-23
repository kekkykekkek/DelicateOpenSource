package dev.delicate.module.modules.render

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.BlockUpdateEvent
import dev.delicate.event.events.ChunkLoadEvent
import dev.delicate.event.events.ChunkUnloadEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.FrustumState
import dev.delicate.render.LineBufferCache
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.render.drawNoBob
import dev.delicate.render.search.SearchChunk
import dev.delicate.render.search.SearchOutline
import dev.delicate.util.input.Keys
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.ChestType
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3f

class Search :
    Module(
        name = "Search",
        description = "Highlights specific blocks in render distance",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_GENERAL, PAGE_STRUCTURES)

    val outlineColor = color("Color", default = ModColor(r = 255, g = 0, b = 255, a = 200)).on(page, PAGE_GENERAL)
    val range = int("Range", "Max distance to highlight", default = 1024, min = 16, max = 8192).on(page, PAGE_GENERAL)
    val maxBoxes = int("Max Boxes", "Cap on blocks drawn per frame", default = 80000, min = 500, max = 160000).on(page, PAGE_GENERAL)
    private val tracers =
        bool("Tracers", "Lines from the crosshair to the nearest clusters of found blocks, one per chunk", false).on(page, PAGE_GENERAL)
    private val maxTracers = int("Max Tracers", "How many clusters get a line, nearest first", 8, 1, 64).on(page, PAGE_GENERAL) { tracers.value }
    private val tracerColor = color("Tracer Color", default = ModColor(255, 0, 255, 160)).on(page, PAGE_GENERAL) { tracers.value }
    private val notify = bool("Notify", "Say in chat when a newly loaded chunk holds a searched block", false).on(page, PAGE_GENERAL)
    private val sound = bool("Sound", "Play a chime with each notification", true).on(page, PAGE_GENERAL) { notify.value || announce.value }
    private val ignoreNatural =
        bool(
            "Ignore Natural",
            "Skip single chests sitting where structures generate them: fortresses, bastions, dungeons, trial chambers, " +
                "ancient cities and end cities. For finding stashes",
            false,
        ).on(page, PAGE_GENERAL)

    private val presets = STRUCTURES.map { bool(it.name, it.description, false).on(page, PAGE_STRUCTURES) }
    private val announce =
        bool("Announce", "Say in chat where each structure is the first time it turns up", true).on(page, PAGE_STRUCTURES)

    val blocks = blocks("Blocks", "The blocks to find").on(page, PAGE_GENERAL)

    private val foundByChunk = Long2ObjectOpenHashMap<SearchChunk>()
    private val outline = SearchOutline(foundByChunk)

    /** Chunks visible this frame, nearest first. */
    private val visibleChunks = LongArrayList(256)
    private val visibleScratch = LongArrayList(256)
    private val sortScratch = LongArrayList(256)

    /** Chunks waiting for a full scan. */
    private val scanQueue = LongArrayList(512)
    private val scanQueued = LongOpenHashSet(512)
    private var scanIndex = 0

    private var bufferedCamPos: Vec3 = Vec3.ZERO
    private var buffersActive = false
    private var uploadedColor = -1

    /** Chunks queued by a full rescan, which are not news and are not announced. */
    private val silentScans = LongOpenHashSet()
    private var lastNotify = 0L
    private var pendingBlocks = 0
    private var pendingChunks = 0
    private var pendingNearest: BlockPos? = null
    private var pendingNearestSq = Double.MAX_VALUE

    /** Nearest clusters for the tracers: packed (distance << 32 | index) and the matching keys. */
    private val tracerOrder = LongArrayList()
    private val tracerKeys = LongArrayList()

    private var cachedTargets: Set<Block> = emptySet()
    private var cachedTargetsKey = 0
    private var cachedTargetsValid = false

    private var presetMask = 0

    /** Structures already announced, so one bastion is one line. */
    private val announced = ArrayList<Pair<Structure, BlockPos>>()

    override fun onRegister() {
        watch(blocks) { rescanAll() }
    }

    override fun onEnable() {
        onEvent<ChunkLoadEvent> { event ->
            if (hasTargets()) enqueueScan(SearchChunk.key(event.chunk.pos.x, event.chunk.pos.z))
        }

        onEvent<BlockUpdateEvent> { event ->
            onBlockUpdate(event.pos, event.state)
        }

        onEvent<ChunkUnloadEvent> { event ->
            val pos = event.chunk.pos
            val unloaded = SearchChunk.key(pos.x, pos.z)
            foundByChunk.remove(unloaded)
            scanQueued.remove(unloaded)
            LineBufferCache.free(unloaded)
            markNeighboursDirty(pos.x, pos.z)
        }

        onEvent<TickEvent> {
            val mask = currentPresetMask()
            if (mask != presetMask) {
                presetMask = mask
                rescanAll()
            }
            syncBufferState()
            drainScans()
            rebuildDirty()
            flushNotifications()
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            if (foundByChunk.isEmpty()) return@onEvent
            val world = mc.level ?: return@onEvent

            val camPos = event.ctx.gameRenderer().mainCamera().position()
            val maxDist = range.value.toDouble()
            val maxDistSq = maxDist * maxDist
            val color = outlineColor.value
            val chunkCullDist = maxDist + CHUNK_DIAGONAL
            val chunkCullDistSq = chunkCullDist * chunkCullDist

            val bottom = world.minY.toDouble()
            val top = bottom + world.height

            var budget = maxBoxes.value

            visibleScratch.clear()
            val iterator = foundByChunk.long2ObjectEntrySet().fastIterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value.segCount == 0) continue

                val key = entry.longKey
                val cx = (key shr 32).toInt()
                val cz = key.toInt()

                val ddx = (cx shl 4) + 8.0 - camPos.x
                val ddz = (cz shl 4) + 8.0 - camPos.z
                if (ddx * ddx + ddz * ddz > chunkCullDistSq) continue

                if (!FrustumState.isVisible(
                        AABB(
                            (cx shl 4).toDouble(),
                            bottom,
                            (cz shl 4).toDouble(),
                            (cx shl 4) + 16.0,
                            top,
                            (cz shl 4) + 16.0,
                        ),
                    )
                ) {
                    continue
                }
                visibleScratch.add(key)
            }
            visibleChunks.clear()
            if (visibleScratch.isEmpty) return@onEvent

            sortNearestFirst(camPos)
            if (tracers.value) drawTracers(event)

            bufferedCamPos = camPos
            if (useBuffers()) return@onEvent

            val width = BoxStyle.lineWidth()

            event.ctx.draw {
                for (k in 0 until visibleChunks.size) {
                    if (budget <= 0) break
                    val data = foundByChunk.get(visibleChunks.getLong(k)) ?: continue
                    val segments = data.segments

                    var i = 0
                    val end = data.segCount * 4
                    while (i < end) {
                        if (budget <= 0) break

                        val sx = segments[i]
                        val sy = segments[i + 1]
                        val sz = segments[i + 2]
                        val packed = segments[i + 3]
                        i += 4

                        val axis = packed ushr 24
                        val len = packed and 0xFFFFFF

                        val half = len * 0.5
                        val dx = sx + (if (axis == SearchOutline.AXIS_X) half else 0.0) - camPos.x
                        val dy = sy + (if (axis == SearchOutline.AXIS_Y) half else 0.0) - camPos.y
                        val dz = sz + (if (axis == SearchOutline.AXIS_Z) half else 0.0) - camPos.z
                        if (dx * dx + dy * dy + dz * dz > maxDistSq) continue

                        val fx = sx.toDouble()
                        val fy = sy.toDouble()
                        val fz = sz.toDouble()
                        val fl = len.toDouble()

                        when (axis) {
                            SearchOutline.AXIS_X -> lineWithNormal(fx, fy, fz, fx + fl, fy, fz, 1f, 0f, 0f, color, width)
                            SearchOutline.AXIS_Y -> lineWithNormal(fx, fy, fz, fx, fy + fl, fz, 0f, 1f, 0f, color, width)
                            else -> lineWithNormal(fx, fy, fz, fx, fy, fz + fl, 0f, 0f, 1f, color, width)
                        }
                        budget--
                    }
                }
            }
        }

        presetMask = currentPresetMask()
        rescanAll()
    }

    private fun currentPresetMask(): Int {
        var mask = 0
        presets.forEachIndexed { i, setting -> if (setting.value) mask = mask or (1 shl i) }
        if (ignoreNatural.value) mask = mask or IGNORE_NATURAL_BIT
        return mask
    }

    private fun hasTargets(): Boolean = blocks.value.isNotEmpty() || presetMask and IGNORE_NATURAL_BIT.inv() != 0

    /** A loot chest where a structure put it: single, on or beside the blocks that structure is built from. */
    private fun naturalChest(
        level: Level,
        pos: BlockPos,
        state: BlockState,
    ): Boolean {
        if (!state.`is`(Blocks.CHEST) && !state.`is`(Blocks.TRAPPED_CHEST)) return false
        if (state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) return false
        val floor = level.getBlockState(pos.below()).block
        val walls = Direction.Plane.HORIZONTAL.map { level.getBlockState(pos.relative(it)).block }
        return when (level.dimension()) {
            Level.NETHER -> floor in NETHER_STRUCTURE || walls.any { it in NETHER_STRUCTURE }

            Level.END -> floor in END_CITY || walls.any { it in END_CITY }

            else ->
                floor == Blocks.MOSSY_COBBLESTONE ||
                    walls.any { it == Blocks.MOSSY_COBBLESTONE } ||
                    (pos.y <= TRIAL_CHAMBER_TOP && (floor in TRIAL_CHAMBER || walls.any { it in TRIAL_CHAMBER })) ||
                    (pos.y < 0 && (floor in ANCIENT_CITY || walls.any { it in ANCIENT_CITY }))
        }
    }

    /** One line per structure, the first time one turns up away from any already announced. */
    private fun noteStructure(
        structure: Structure,
        pos: BlockPos,
    ) {
        if (announced.any { it.first === structure && it.second.distSqr(pos) < structure.spacing * structure.spacing }) return
        announced.add(structure to pos)
        if (!announce.value) return
        val player = mc.player
        val where = player?.let { " §7(${Math.sqrt(it.distanceToSqr(Vec3.atCenterOf(pos))).toInt()}m)" } ?: ""
        CommandManager.chat("§dSearch §7found §f${structure.label} §7at §f${pos.x} ${pos.y} ${pos.z}$where")
        if (sound.value) player?.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 0.6f, 1.6f)
    }

    /** One line to the centre of the finds in each of the nearest chunks, on screen or not. */
    private fun drawTracers(event: RenderWorldEvent) {
        val cam = event.ctx.gameRenderer().mainCamera()
        val camPos = cam.position()
        val limit = range.value.toDouble()

        tracerOrder.clear()
        tracerKeys.clear()
        val iterator = foundByChunk.long2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val data = entry.value
            if (data.count <= 0) continue
            val dx = data.sumX.toDouble() / data.count + 0.5 - camPos.x
            val dy = data.sumY.toDouble() / data.count + 0.5 - camPos.y
            val dz = data.sumZ.toDouble() / data.count + 0.5 - camPos.z
            val dist = Math.sqrt(dx * dx + dy * dy + dz * dz)
            if (dist > limit) continue
            tracerOrder.add((dist.toLong().coerceIn(0L, Int.MAX_VALUE.toLong()) shl 32) or tracerKeys.size.toLong())
            tracerKeys.add(entry.longKey)
        }
        if (tracerOrder.isEmpty) return
        java.util.Arrays.sort(tracerOrder.elements(), 0, tracerOrder.size)

        val offset = Vector3f(0f, 0f, -0.1f)
        cam.rotation().transform(offset)
        val sx = camPos.x + offset.x
        val sy = camPos.y + offset.y
        val sz = camPos.z + offset.z
        val color = tracerColor.value
        val shown = minOf(maxTracers.value, tracerOrder.size)

        event.ctx.drawNoBob {
            for (i in 0 until shown) {
                val key = tracerKeys.getLong((tracerOrder.getLong(i) and 0xFFFFFFFFL).toInt())
                val data = foundByChunk.get(key) ?: continue
                val tx = data.sumX.toDouble() / data.count + 0.5
                val ty = data.sumY.toDouble() / data.count + 0.5
                val tz = data.sumZ.toDouble() / data.count + 0.5
                line(sx, sy, sz, tx, ty, tz, color, BoxStyle.lineWidth())
            }
        }
    }

    /** Queues the finds in a chunk that has just loaded; [flushNotifications] says them. */
    private fun announce(
        key: Long,
        data: SearchChunk,
    ) {
        if (silentScans.remove(key) || !notify.value) return
        pendingBlocks += data.count
        pendingChunks++
        val player = mc.player ?: return
        val x = data.sumX / data.count
        val y = data.sumY / data.count
        val z = data.sumZ / data.count
        val distSq = player.distanceToSqr(x + 0.5, y + 0.5, z + 0.5)
        if (distSq < pendingNearestSq) {
            pendingNearestSq = distSq
            pendingNearest = BlockPos(x.toInt(), y.toInt(), z.toInt())
        }
    }

    /** One line a second at most, covering everything found since the last one. */
    private fun flushNotifications() {
        if (pendingChunks == 0) return
        val now = System.currentTimeMillis()
        if (now - lastNotify < NOTIFY_INTERVAL_MS) return
        lastNotify = now

        val nearest = pendingNearest
        val player = mc.player
        val distance = if (player != null && nearest != null) Math.sqrt(pendingNearestSq).toInt() else 0
        val blocks = if (pendingBlocks == 1) "block" else "blocks"
        val chunks = if (pendingChunks == 1) "" else " in §f$pendingChunks §7chunks"
        val where = if (nearest != null) ", nearest §f${nearest.x} ${nearest.y} ${nearest.z} §7(${distance}m)" else ""
        CommandManager.chat("§dSearch §7found §f$pendingBlocks §7$blocks$chunks$where")
        if (sound.value) player?.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 0.6f, 1.6f)

        pendingBlocks = 0
        pendingChunks = 0
        pendingNearest = null
        pendingNearestSq = Double.MAX_VALUE
    }

    /** Orders [visibleScratch] by distance into [visibleChunks] without boxing. */
    private fun sortNearestFirst(camPos: Vec3) {
        sortScratch.clear()
        for (i in 0 until visibleScratch.size) {
            val key = visibleScratch.getLong(i)
            val ddx = (((key shr 32).toInt()) shl 4) + 8.0 - camPos.x
            val ddz = ((key.toInt()) shl 4) + 8.0 - camPos.z
            val distSq = (ddx * ddx + ddz * ddz).toLong().coerceIn(0L, Int.MAX_VALUE.toLong())
            sortScratch.add((distSq shl 32) or i.toLong())
        }

        java.util.Arrays.sort(sortScratch.elements(), 0, sortScratch.size)

        for (i in 0 until sortScratch.size) {
            visibleChunks.add(visibleScratch.getLong((sortScratch.getLong(i) and 0xFFFFFFFFL).toInt()))
        }
    }

    private fun enqueueScan(key: Long) {
        if (scanQueued.add(key)) scanQueue.add(key)
    }

    /** Queued by a rescan: what it finds was already there, so it is not announced. */
    private fun enqueueSilent(key: Long) {
        silentScans.add(key)
        enqueueScan(key)
    }

    /** Scans queued chunks until the time budget runs out; always makes progress. */
    private fun drainScans() {
        if (scanIndex >= scanQueue.size) {
            scanQueue.clear()
            scanQueued.clear()
            scanIndex = 0
            return
        }

        val world = mc.level ?: return
        val start = System.nanoTime()
        var scanned = 0

        while (scanIndex < scanQueue.size) {
            if (scanned > 0 && System.nanoTime() - start > SCAN_BUDGET_NANOS) break

            val key = scanQueue.getLong(scanIndex)
            scanIndex++
            scanQueued.remove(key)

            val chunk = world.chunkSource.getChunk((key shr 32).toInt(), key.toInt(), ChunkStatus.FULL, false) ?: continue
            scanChunk(chunk)
            scanned++
        }
    }

    /** Rebuilds dirty silhouettes under a time budget. */
    private fun rebuildDirty() {
        val start = System.nanoTime()
        var rebuilt = 0

        val iterator = foundByChunk.long2ObjectEntrySet().fastIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val data = entry.value
            if (!data.dirty) continue
            if (rebuilt > 0 && System.nanoTime() - start > REBUILD_BUDGET_NANOS) break

            val key = entry.longKey
            outline.rebuild(key, data, mc.level?.minY ?: 0)
            if (useBuffers()) LineBufferCache.upload(key, (key shr 32).toInt() shl 4, key.toInt() shl 4, data.segments, data.segCount, outlineColor.value)
            rebuilt++
        }
    }

    /** Silhouettes normally come from cached GPU buffers ([LineBufferCache]). */
    private fun useBuffers(): Boolean = !LineBufferCache.failed

    private fun syncBufferState() {
        val active = useBuffers()
        val color = outlineColor.value.argb

        if (active == buffersActive && (!active || color == uploadedColor)) return

        if (active) {
            for (data in foundByChunk.values) {
                data.dirty = true
            }
        } else {
            LineBufferCache.clear()
        }
        buffersActive = active
        uploadedColor = color
    }

    fun drawBuffered() {
        if (!enabled || !useBuffers()) return
        if (visibleChunks.isEmpty()) return

        LineBufferCache.draw(visibleChunks, bufferedCamPos, maxBoxes.value)
        visibleChunks.clear()
    }

    override fun onDisable() {
        clearResults()
    }

    override fun onReset(reason: ResetReason) {
        clearResults()
        announced.clear()
        outline.forget()
        cachedTargetsValid = false

        if (enabled) rescanAll()
    }

    private fun clearResults() {
        silentScans.clear()
        pendingBlocks = 0
        pendingChunks = 0
        pendingNearest = null
        pendingNearestSq = Double.MAX_VALUE
        foundByChunk.clear()
        visibleChunks.clear()
        scanQueue.clear()
        scanQueued.clear()
        scanIndex = 0
        LineBufferCache.clear()
        buffersActive = false
    }

    /** Drops every result and queues the view distance for scanning, nearest chunk first. */
    fun rescanAll() {
        foundByChunk.clear()
        scanQueue.clear()
        scanQueued.clear()
        scanIndex = 0
        LineBufferCache.clear()
        cachedTargetsValid = false
        if (!enabled || !hasTargets()) return
        if (mc.level == null) return
        val player = mc.player ?: return

        val radius =
            mc.options.renderDistance().get()
                .coerceAtMost(16)
        val cx = player.chunkPosition().x
        val cz = player.chunkPosition().z

        for (ring in 0..radius) {
            if (ring == 0) {
                enqueueSilent(SearchChunk.key(cx, cz))
                continue
            }
            for (dx in -ring..ring) {
                enqueueSilent(SearchChunk.key(cx + dx, cz - ring))
                enqueueSilent(SearchChunk.key(cx + dx, cz + ring))
            }
            for (dz in -ring + 1..ring - 1) {
                enqueueSilent(SearchChunk.key(cx - ring, cz + dz))
                enqueueSilent(SearchChunk.key(cx + ring, cz + dz))
            }
        }
    }

    fun scanChunk(chunk: LevelChunk) {
        val targets = resolveTargets()
        if (targets.isEmpty()) return
        val level = chunk.level
        val cursor = BlockPos.MutableBlockPos()

        val predicate = { state: BlockState -> state.block in targets }
        val key = SearchChunk.key(chunk.pos.x, chunk.pos.z)

        val bottomY = chunk.minY
        val sections = chunk.sections
        val startX = chunk.pos.getMinBlockX()
        val startZ = chunk.pos.getMinBlockZ()

        val data = SearchChunk(bottomY, sections.size)
        val markers = activeMarkers()
        var structures: HashMap<Structure, BlockPos>? = null

        for (i in sections.indices) {
            val section = sections[i]
            if (section.hasOnlyAir()) continue

            if (!section.maybeHas(predicate)) continue

            val baseY = bottomY + i * 16
            for (x in 0..15) {
                for (y in 0..15) {
                    for (z in 0..15) {
                        val state = section.getBlockState(x, y, z)
                        if (state.block in targets) {
                            if (ignoreNatural.value && naturalChest(level, cursor.set(startX + x, baseY + y, startZ + z), state)) continue
                            data.add(startX + x, baseY + y, startZ + z)
                            val structure = markers[state.block] ?: continue
                            val found = structures ?: HashMap<Structure, BlockPos>().also { structures = it }
                            found.putIfAbsent(structure, BlockPos(startX + x, baseY + y, startZ + z))
                        }
                    }
                }
            }
        }

        structures?.forEach { (structure, pos) -> noteStructure(structure, pos) }

        if (data.count > 0) {
            val known = foundByChunk.containsKey(key)
            foundByChunk.put(key, data)
            if (!known) announce(key, data) else silentScans.remove(key)
        } else {
            silentScans.remove(key)
            foundByChunk.remove(key)
        }
        markNeighboursDirty(chunk.pos.x, chunk.pos.z)
    }

    fun onBlockUpdate(
        pos: BlockPos,
        newState: BlockState,
    ) {
        if (!enabled || !hasTargets()) return

        val targets = resolveTargets()
        val cx = pos.x shr 4
        val cz = pos.z shr 4
        val key = SearchChunk.key(cx, cz)

        if (newState.block in targets && !(ignoreNatural.value && mc.level?.let { naturalChest(it, pos, newState) } == true)) {
            val world = mc.level ?: return
            var data = foundByChunk.get(key)
            if (data == null) {
                data = SearchChunk(world.minY, world.sectionsCount)
                foundByChunk.put(key, data)
            }
            data.add(pos.x, pos.y, pos.z)
            data.dirty = true
        } else {
            val data = foundByChunk.get(key) ?: return
            if (!data.remove(pos.x, pos.y, pos.z)) return
            data.dirty = true
        }

        val lx = pos.x and 15
        val lz = pos.z and 15
        if (lx != 0 && lx != 15 && lz != 0 && lz != 15) return

        if (lx == 0) markDirty(cx - 1, cz)
        if (lx == 15) markDirty(cx + 1, cz)
        if (lz == 0) markDirty(cx, cz - 1)
        if (lz == 15) markDirty(cx, cz + 1)
        if (lx == 0 && lz == 0) markDirty(cx - 1, cz - 1)
        if (lx == 0 && lz == 15) markDirty(cx - 1, cz + 1)
        if (lx == 15 && lz == 0) markDirty(cx + 1, cz - 1)
        if (lx == 15 && lz == 15) markDirty(cx + 1, cz + 1)
    }

    private fun markDirty(
        cx: Int,
        cz: Int,
    ) {
        foundByChunk.get(SearchChunk.key(cx, cz))?.dirty = true
    }

    private fun markNeighboursDirty(
        cx: Int,
        cz: Int,
    ) {
        for (dx in -1..1) {
            for (dz in -1..1) {
                if (dx == 0 && dz == 0) continue
                markDirty(cx + dx, cz + dz)
            }
        }
    }

    /** The marker blocks of the structures switched on. */
    private fun activeMarkers(): Map<Block, Structure> {
        val markers = HashMap<Block, Structure>()
        STRUCTURES.forEachIndexed { i, structure ->
            if (presetMask and (1 shl i) != 0) structure.markers.forEach { markers[it] = structure }
        }
        return markers
    }

    private fun resolveTargets(): Set<Block> {
        val key = blocks.revision * PRIME + presetMask
        if (cachedTargetsValid && key == cachedTargetsKey) return cachedTargets

        cachedTargets =
            blocks.value
                .mapNotNull { id ->
                    BuiltInRegistries.BLOCK.getOptional(Identifier.parse(id)).orElse(null)
                }.toSet() + activeMarkers().keys
        cachedTargetsKey = key
        cachedTargetsValid = true
        return cachedTargets
    }

    private class Structure(
        val name: String,
        val label: String,
        val description: String,
        val spacing: Int,
        val markers: List<Block>,
    )

    companion object {
        private const val CHUNK_DIAGONAL = 11.4

        private const val PAGE_GENERAL = "General"
        private const val PAGE_STRUCTURES = "Structures"
        private const val PRIME = 31
        private const val IGNORE_NATURAL_BIT = 1 shl 30

        /** Trial chambers generate from y -40 to about 0; this leaves room for their tops. */
        private const val TRIAL_CHAMBER_TOP = 34

        private val NETHER_STRUCTURE =
            setOf(
                Blocks.NETHER_BRICKS,
                Blocks.BLACKSTONE,
                Blocks.POLISHED_BLACKSTONE,
                Blocks.POLISHED_BLACKSTONE_BRICKS,
                Blocks.CRACKED_POLISHED_BLACKSTONE_BRICKS,
                Blocks.CHISELED_POLISHED_BLACKSTONE,
                Blocks.GILDED_BLACKSTONE,
                Blocks.BASALT,
            )
        private val END_CITY =
            setOf(
                Blocks.PURPUR_BLOCK,
                Blocks.PURPUR_PILLAR,
                Blocks.END_STONE_BRICKS,
            )
        private val TRIAL_CHAMBER =
            setOf(
                Blocks.TUFF_BRICKS,
                Blocks.CHISELED_TUFF_BRICKS,
                Blocks.POLISHED_TUFF,
                Blocks.CHISELED_TUFF,
            )
        private val ANCIENT_CITY =
            setOf(
                Blocks.DEEPSLATE_TILES,
                Blocks.CRACKED_DEEPSLATE_TILES,
                Blocks.DEEPSLATE_BRICKS,
                Blocks.CRACKED_DEEPSLATE_BRICKS,
                Blocks.POLISHED_DEEPSLATE,
                Blocks.REINFORCED_DEEPSLATE,
                Blocks.SCULK,
            )

        private val STRUCTURES =
            listOf(
                Structure("Spawners", "spawner", "Mob spawners: dungeons, mineshafts, fortresses and mansions", 6, listOf(Blocks.SPAWNER)),
                Structure("Fortress", "a nether fortress", "Nether fortresses, by their nether brick fences", 160, listOf(Blocks.NETHER_BRICK_FENCE)),
                Structure("Bastion", "a bastion", "Bastion remnants, by their gilded blackstone", 96, listOf(Blocks.GILDED_BLACKSTONE)),
                Structure(
                    "Ancient City",
                    "an ancient city",
                    "Ancient cities, by their reinforced deepslate",
                    160,
                    listOf(Blocks.REINFORCED_DEEPSLATE),
                ),
                Structure(
                    "Trial Chambers",
                    "trial chambers",
                    "Trial chambers, by their trial spawners and vaults",
                    96,
                    listOf(Blocks.TRIAL_SPAWNER, Blocks.VAULT),
                ),
                Structure("Stronghold", "a stronghold portal", "Stronghold portal rooms, by their end portal frames", 64, listOf(Blocks.END_PORTAL_FRAME)),
                Structure("Monument", "an ocean monument", "Ocean monuments, by their sea lanterns", 96, listOf(Blocks.SEA_LANTERN)),
                Structure("End City", "an end city", "End cities, by their purpur", 128, listOf(Blocks.PURPUR_BLOCK, Blocks.PURPUR_PILLAR)),
            )

        /** Silhouette rebuild time per tick; at least one chunk is always rebuilt. */
        private const val REBUILD_BUDGET_NANOS = 2_000_000L

        /** Chunk scan time per tick; at least one chunk is always scanned. */
        private const val SCAN_BUDGET_NANOS = 2_000_000L

        private const val NOTIFY_INTERVAL_MS = 1000L
    }
}
