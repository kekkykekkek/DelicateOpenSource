package dev.delicate.module.modules.world

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.BlockUpdateEvent
import dev.delicate.event.events.ChunkLoadEvent
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.DrawScope
import dev.delicate.render.FrustumState
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ServerQueue
import dev.delicate.util.input.Keys
import dev.delicate.util.world.ChunkAge
import dev.delicate.util.world.ChunkEra
import dev.delicate.util.world.ChunkEraScan
import dev.delicate.util.world.FlightEdges
import dev.delicate.util.world.ServerStorage
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongIterator
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.LongSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket
import net.minecraft.util.BitStorage
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.HashMapPalette
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.phys.AABB
import java.io.File
import java.util.function.Predicate

class NewChunks :
    Module(
        name = "NewChunks",
        description = "Marks chunks the server generated fresh instead of loading from disk, and dates old land",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_DETECT, PAGE_RENDER, PAGE_MISC)

    val paletteScan = bool("Palette Scan", "Classify arriving chunks from the palette the server sent", true).on(page, PAGE_DETECT)
    val paletteMode =
        enum(
            "Palette Mode",
            listOf(MODE_AGE, MODE_VOTE),
            1,
            "Which test draws new chunks. Vote, the first-entry heuristic, holds up best under Paper's Anti-Xray but misses " +
                "new End land. Age reads generation's leftovers, as XaeroPlus does, and finds old land too, but Anti-Xray " +
                "can make old land look new to it. Both are kept either way, and TrailFinder and TrailFollower use Age",
        ).on(page, PAGE_DETECT) { paletteScan.value }
    val liquidScan = bool("Liquid Old Scan", "Mark arriving chunks that already hold settled flow as old", true).on(page, PAGE_DETECT)
    val liquidUpdates = bool("Liquid Updates", "Mark a chunk new when flow spreads out of a source inside it", true).on(page, PAGE_DETECT)
    val ownEdges =
        bool(
            "Own Edges",
            "Remember the land the server made around you but never sent. It reads old when you come back, so TrailFinder " +
                "and TrailFollower leave your own flight's edges out rather than take them for trails",
            true,
        ).on(page, PAGE_DETECT)
    val dateLand =
        bool(
            "Date Land",
            "Date land by what it holds: 1.12-era (before 1.13, or 1.16 in the Nether), modern, or a newer version's " +
                "biomes. Anti-Xray that swaps in random blocks breaks it",
            true,
        ).on(page, PAGE_DETECT)
    val recentSince =
        enum(
            "Recent Since",
            listOf(SINCE_PALE, SINCE_SULFUR, SINCE_DAPPLED),
            0,
            "Land drawn as recent: 1.21.4 holds pale gardens (2b2t's newest), 26.2 sulfur caves, 26.3 dappled forests (6b6t)",
        ).on(page, PAGE_DETECT) { dateLand.value }

    val chunkColor = color("Color", default = ModColor(r = 255, g = 60, b = 60, a = 120)).on(page, PAGE_RENDER)
    val showOld = bool("Show Old", "Also draw the chunks detected as loaded from disk", false).on(page, PAGE_RENDER)
    val oldColor = color("Old Color", default = ModColor(r = 60, g = 255, b = 90, a = 60)).on(page, PAGE_RENDER)
    val showLegacy =
        bool("Show 1.12-Era", "Draw old land dated 1.12-era (pre-1.16 in the Nether), where the oldest bases are", false)
            .on(page, PAGE_RENDER) { dateLand.value }
    val legacyColor =
        color("1.12-Era Color", default = ModColor(r = 255, g = 185, b = 40, a = 90))
            .on(page, PAGE_RENDER) { dateLand.value && showLegacy.value }
    val showRecent =
        bool("Show Recent", "Draw old land dated as recent (Recent Since)", false).on(page, PAGE_RENDER) { dateLand.value }
    val recentColor =
        color("Recent Color", default = ModColor(r = 70, g = 170, b = 255, a = 90))
            .on(page, PAGE_RENDER) { dateLand.value && showRecent.value }

    val filled = bool("Filled", "Fill the marker as well as outlining it", true).on(page, PAGE_RENDER)
    val range = int("Range", "Max distance to render", default = 512, min = 32, max = 4096).on(page, PAGE_RENDER)
    val maxRender = int("Max Render", "Cap on markers drawn per frame", default = 4096, min = 64, max = 32768).on(page, PAGE_RENDER)

    val yMode = enum("Y Mode", listOf("Bottom", "Player", "Fixed"), 0, "Height the marker is drawn at").on(page, PAGE_RENDER)
    val fixedY = int("Fixed Y", "Y used in Fixed mode", default = 64, min = -64, max = 320).on(page, PAGE_RENDER)
    val height = float("Height", "Marker box height", 1f, 0.1f, 8f).on(page, PAGE_RENDER)

    val keepOnDisable = bool("Keep On Disable", "Hold tracked chunks in memory while the module is off", true).on(page, PAGE_MISC)
    val save =
        bool("Save", "Remember tracked chunks per server and dimension, across relogs, dimension changes and restarts", true)
            .on(page, PAGE_MISC)
    val maxSaved =
        int(
            "Max Saved",
            "Chunks of each kind kept on disk per dimension, nearest to where you last were",
            default = 1_000_000,
            min = 10_000,
            max = NewChunksFile.MAX_KEYS,
        ).on(page, PAGE_MISC)
    val notify = bool("Notify", "Print new chunk coordinates to chat", false).on(page, PAGE_MISC)
    val debug = bool("Debug", "Show detection counters", false).on(page, PAGE_MISC)

    /** The chunks of [storeKey]: one server's dimension. A chunk keeps the kind it was first given. */
    private var newChunks = LongOpenHashSet()
    private var oldChunks = LongOpenHashSet()

    /** Chunks Vote called new, or Liquid Updates did: drawn instead of [newChunks] while Palette Mode is Vote. */
    private var voteNew = LongOpenHashSet()

    /** [ChunkEra] codes of the dated chunks, apart from the kinds: the palette and the land's age are separate facts. */
    private var eras = Long2ByteOpenHashMap()

    /** The edges of your own flights in these sets' dimension: land made for you and never sent, old when you come back. */
    private var edges = FlightEdges()

    /** The view distance the server gave at login, and the chunk radius it set since; it builds land past the larger. */
    @Volatile private var loginRadius = 0

    @Volatile private var cacheRadius = 0

    /** Own Edges as last seen, so turning it over makes TrailFinder look again. */
    private var edgesOn = true

    /** `server|dimension` of the sets above, and their file; null before the first world. */
    private var storeKey: String? = null
    private var storeFile: File? = null

    /** The file was read into the sets, so writing them cannot drop what it held; false while Save was off. */
    private var storeRead = false

    /** The level the sets were matched to last, so a level seen before costs nothing. */
    private var syncedLevel: Level? = null

    /** Changed since the last save. */
    private var dirty = false
    private var saveTicks = 0
    private var refreshTicks = 0
    private var visibleStale = true

    /** Bumped on every change to the sets, so readers can tell when to look again. */
    var changes = 0L
        private set

    /** Where you were in the sets' dimension, which a capped save keeps nearest. */
    private var centerX = 0
    private var centerZ = 0

    /** One colour of marker: what is in range, and what of it is on screen this frame. */
    private class Layer {
        val visible = LongArrayList()
        val frame = LongArrayList()
        val boxes = ArrayList<AABB>()

        fun clearFrame() {
            frame.clear()
            boxes.clear()
        }
    }

    private val layers = Array(LAYERS) { Layer() }

    private val sortScratch = LongArrayList()
    private val trimScratch = LongArrayList()

    private var usedEntries = BooleanArray(256)
    private val ageCounts = ChunkAge.Counts()

    private var statLoaded = 0
    private var statPaletteNew = 0
    private var statPaletteOld = 0
    private var statLiquidNew = 0
    private var statFluidOld = 0
    private var statDrawn = 0
    private var statFlow = 0
    private var statVetoed = 0
    private var statNoSource = 0
    private val statEras = IntArray(ERA_CODES)

    /** Debug: totals of the Age test's signals, fresh and clean, per kind of palette. */
    private val statSignals = IntArray(6)

    override fun onEnable() {
        onEvent<ChunkLoadEvent> { event ->
            val chunk = event.chunk
            // The chunk's own level: chunks of a new dimension can arrive before the tick sees the level change.
            sync(chunk.level)
            if (ServerQueue.inQueue) return@onEvent
            statLoaded++

            val key = chunkKey(chunk.pos.x, chunk.pos.z)
            edges.arrived(key)
            if (dateLand.value && !eras.containsKey(key)) date(chunk, key)
            if (paletteScan.value && !voteNew.contains(key) && paletteSaysNew(chunk)) showNew(key)
            if (newChunks.contains(key) || oldChunks.contains(key)) return@onEvent

            if (paletteScan.value) {
                when (paletteVerdict(chunk)) {
                    ChunkAge.NEW -> {
                        statPaletteNew++
                        markNew(key)
                        return@onEvent
                    }

                    ChunkAge.OLD -> {
                        statPaletteOld++
                        markOld(key)
                        return@onEvent
                    }
                }
            }

            if (liquidScan.value && hasSettledFlow(chunk)) {
                statFluidOld++
                markOld(key)
                return@onEvent
            }
        }

        onEvent<BlockUpdateEvent> { event ->
            if (!liquidUpdates.value) return@onEvent
            sync(mc.level)

            val fluid = event.state.fluidState
            if (fluid.isEmpty || fluid.isSource) return@onEvent

            statFlow++

            val key = chunkKey(event.pos.x shr 4, event.pos.z shr 4)
            if (newChunks.contains(key) && voteNew.contains(key)) return@onEvent
            if (oldChunks.contains(key)) {
                statVetoed++
                return@onEvent
            }

            val world = mc.level ?: return@onEvent
            val fluidBlock = fluid.createLegacyBlock().block

            for (dir in SEARCH_DIRS) {
                val neighbour = world.getFluidState(event.pos.relative(dir))
                if (!neighbour.isSource || neighbour.createLegacyBlock().block !== fluidBlock) continue

                statLiquidNew++
                if (!newChunks.contains(key)) markNew(key)
                if (!voteNew.contains(key)) showNew(key)
                return@onEvent
            }

            statNoSource++
        }

        // On the network thread: only the two numbers are kept.
        onEvent<PacketReceiveEvent> { event ->
            when (val packet = event.packet) {
                is ClientboundLoginPacket -> {
                    loginRadius = packet.chunkRadius()
                    cacheRadius = 0
                }

                is ClientboundSetChunkCacheRadiusPacket -> cacheRadius = packet.radius
            }
        }

        onEvent<TickEvent> { event ->
            sync(event.mc.level)
            val player = event.mc.player ?: return@onEvent
            centerX = player.blockX shr 4
            centerZ = player.blockZ shr 4
            trackEdges()

            // A walk over every tracked chunk, which saved ones make large: a few times a second is enough.
            if (visibleStale || ++refreshTicks >= REFRESH_TICKS) {
                visibleStale = false
                refreshTicks = 0
                refreshVisible(player.x, player.z)
            }

            if (dirty && ++saveTicks >= SAVE_TICKS) persist(wait = false)
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            if (layers.all { it.visible.isEmpty() }) return@onEvent

            val player = mc.player ?: return@onEvent
            val world = mc.level ?: return@onEvent
            val (baseY, top) = markerSpan(player, world)

            statDrawn = 0
            for (layer in layers) {
                cullToFrustum(layer, baseY, top)
                statDrawn += layer.frame.size
            }
            if (statDrawn == 0) return@onEvent

            val colors = arrayOf(chunkColor.value, recentColor.value, legacyColor.value, oldColor.value)
            event.ctx.draw {
                if (filled.value) {
                    for (i in layers.indices) fillMarkers(layers[i], i, colors[i])
                }
                for (i in layers.indices) outlineMarkers(layers[i], i, colors[i], baseY, top)
            }
        }

        onEvent<RenderHudEvent> { event ->
            if (!debug.value) return@onEvent

            val renderer = mc.font
            var y = 120

            for (line in debugLines()) {
                event.context.drawFontShadow(renderer, line, 4, y, 0xFFFFFFFF.toInt())
                y += renderer.lineHeight + 1
            }
        }
    }

    /** The bottom and top of the marker boxes, by Y Mode; TrailFinder draws in the same band. */
    fun markerSpan(
        player: LocalPlayer,
        world: ClientLevel,
    ): Pair<Double, Double> = when (yMode.current) {
        "Player" -> player.y to player.y + height.value
        "Fixed" -> fixedY.value.toDouble() to fixedY.value + height.value.toDouble()
        else -> world.minY.toDouble() - height.value to world.minY.toDouble()
    }

    /** The marker colour [key] is drawn in: [L_NEW] first, then the land's age, then plain old; -1 for none. */
    private fun layerOf(key: Long): Int {
        if (drawnNew().contains(key)) return L_NEW
        if (dateLand.value) {
            val era = eras.get(key).toInt()
            if (showRecent.value && ChunkEra.isSince(era, recentEra())) return L_RECENT
            if (showLegacy.value && era == ChunkEra.LEGACY) return L_LEGACY
        }
        return if (showOld.value && oldChunks.contains(key)) L_OLD else -1
    }

    private fun recentEra(): Int = when (recentSince.current) {
        SINCE_SULFUR -> ChunkEra.SULFUR
        SINCE_DAPPLED -> ChunkEra.DAPPLED
        else -> ChunkEra.PALE
    }

    private fun refreshVisible(
        px: Double,
        pz: Double,
    ) {
        val cullDist = range.value + CHUNK_DIAGONAL
        val cullDistSq = cullDist * cullDist

        for (layer in layers) layer.visible.clear()
        collectInRange(drawnNew().iterator(), px, pz, cullDistSq, 1 shl L_NEW)
        if (dateLand.value && (showRecent.value || showLegacy.value)) {
            val dated: LongSet = eras.keys
            collectInRange(dated.iterator(), px, pz, cullDistSq, (1 shl L_RECENT) or (1 shl L_LEGACY))
        }
        if (showOld.value) collectInRange(oldChunks.iterator(), px, pz, cullDistSq, 1 shl L_OLD)

        var budget = maxRender.value
        for (layer in layers) {
            trimToNearest(layer.visible, budget, px, pz)
            budget = (budget - layer.visible.size).coerceAtLeast(0)
        }
    }

    /** Adds the chunks [iterator] gives that are in range and drawn in one of the [layerMask] layers. */
    private fun collectInRange(
        iterator: LongIterator,
        px: Double,
        pz: Double,
        cullDistSq: Double,
        layerMask: Int,
    ) {
        while (iterator.hasNext()) {
            val key = iterator.nextLong()

            val dx = centerX(key) - px
            val dz = centerZ(key) - pz
            if (dx * dx + dz * dz > cullDistSq) continue

            val layer = layerOf(key)
            if (layer < 0 || (layerMask shr layer) and 1 == 0) continue
            layers[layer].visible.add(key)
        }
    }

    private fun trimToNearest(
        keys: LongArrayList,
        cap: Int,
        px: Double,
        pz: Double,
    ) {
        if (keys.size <= cap) return
        if (cap == 0) {
            keys.clear()
            return
        }

        sortScratch.clear()
        for (i in 0 until keys.size) {
            val key = keys.getLong(i)
            val dx = centerX(key) - px
            val dz = centerZ(key) - pz
            val distSq = (dx * dx + dz * dz).toLong().coerceIn(0L, Int.MAX_VALUE.toLong())
            sortScratch.add((distSq shl 32) or i.toLong())
        }

        java.util.Arrays.sort(sortScratch.elements(), 0, sortScratch.size)

        trimScratch.clear()
        for (i in 0 until cap) {
            trimScratch.add(keys.getLong((sortScratch.getLong(i) and 0xFFFFFFFFL).toInt()))
        }

        keys.clear()
        keys.addAll(trimScratch)
    }

    private fun cullToFrustum(
        layer: Layer,
        baseY: Double,
        top: Double,
    ) {
        layer.clearFrame()
        val keys = layer.visible

        for (i in 0 until keys.size) {
            val key = keys.getLong(i)
            val x = ((key shr 32).toInt() shl 4).toDouble()
            val z = (key.toInt() shl 4).toDouble()

            val box = AABB(x, baseY, z, x + 16.0, top, z + 16.0)
            if (!FrustumState.isVisible(box)) continue

            layer.frame.add(key)
            layer.boxes.add(box)
        }
    }

    private fun DrawScope.fillMarkers(
        layer: Layer,
        index: Int,
        color: ModColor,
    ) {
        val keys = layer.frame
        for (i in 0 until keys.size) {
            val key = keys.getLong(i)
            val cx = (key shr 32).toInt()
            val cz = key.toInt()

            var faces = DrawScope.FACE_DOWN or DrawScope.FACE_UP
            if (layerOf(chunkKey(cx - 1, cz)) != index) faces = faces or DrawScope.FACE_WEST
            if (layerOf(chunkKey(cx + 1, cz)) != index) faces = faces or DrawScope.FACE_EAST
            if (layerOf(chunkKey(cx, cz - 1)) != index) faces = faces or DrawScope.FACE_NORTH
            if (layerOf(chunkKey(cx, cz + 1)) != index) faces = faces or DrawScope.FACE_SOUTH

            filledBox(layer.boxes[i], color, faces)
        }
    }

    private fun DrawScope.outlineMarkers(
        layer: Layer,
        index: Int,
        color: ModColor,
        baseY: Double,
        top: Double,
    ) {
        val y1 = baseY
        val y2 = top
        val keys = layer.frame

        for (i in 0 until keys.size) {
            val key = keys.getLong(i)
            val cx = (key shr 32).toInt()
            val cz = key.toInt()

            val x1 = (cx shl 4).toDouble()
            val z1 = (cz shl 4).toDouble()
            val x2 = x1 + 16
            val z2 = z1 + 16

            val east = layerOf(chunkKey(cx + 1, cz)) == index
            val south = layerOf(chunkKey(cx, cz + 1)) == index
            val southEast = layerOf(chunkKey(cx + 1, cz + 1)) == index

            lineWithNormal(x1, y1, z1, x2, y1, z1, 1f, 0f, 0f, color)
            lineWithNormal(x1, y2, z1, x2, y2, z1, 1f, 0f, 0f, color)
            lineWithNormal(x1, y1, z1, x1, y1, z2, 0f, 0f, 1f, color)
            lineWithNormal(x1, y2, z1, x1, y2, z2, 0f, 0f, 1f, color)
            lineWithNormal(x1, y1, z1, x1, y2, z1, 0f, 1f, 0f, color)

            if (!south) {
                lineWithNormal(x1, y1, z2, x2, y1, z2, 1f, 0f, 0f, color)
                lineWithNormal(x1, y2, z2, x2, y2, z2, 1f, 0f, 0f, color)
                lineWithNormal(x1, y1, z2, x1, y2, z2, 0f, 1f, 0f, color)
            }

            if (!east) {
                lineWithNormal(x2, y1, z1, x2, y1, z2, 0f, 0f, 1f, color)
                lineWithNormal(x2, y2, z1, x2, y2, z2, 0f, 0f, 1f, color)
                lineWithNormal(x2, y1, z1, x2, y2, z1, 0f, 1f, 0f, color)
            }

            if (!southEast) lineWithNormal(x2, y1, z2, x2, y2, z2, 0f, 1f, 0f, color)
        }
    }

    /** [ChunkAge.NEW], [ChunkAge.OLD] or [ChunkAge.UNKNOWN] from the palettes, by Age, whatever draws. */
    private fun paletteVerdict(chunk: LevelChunk): Int {
        if (!debug.value) return ChunkAge.judge(chunk)

        val verdict = ChunkAge.judge(chunk, ageCounts)
        statSignals[0] += ageCounts.linearFresh
        statSignals[1] += ageCounts.linearClean
        statSignals[2] += ageCounts.hashFresh
        statSignals[3] += ageCounts.hashClean
        statSignals[4] += ageCounts.biomeFresh
        statSignals[5] += ageCounts.biomeClean
        return verdict
    }

    private fun paletteSaysNew(chunk: LevelChunk): Boolean {
        val dimension = mc.level?.dimension() ?: return false
        val isEnd = dimension === Level.END
        val surfaceLike = !isEnd && dimension !== Level.NETHER

        var sections = 0
        var votes = 0

        for (section in chunk.sections) {
            if (section.hasOnlyAir()) continue

            val data = section.states.data
            val palette = data.palette()
            val size = palette.size

            var score = 0

            if (palette is HashMapPalette<*> && size > 1) {
                val used = countUsedEntries(data.storage(), size)
                if (used > 1 && used < size) score += 2
            }

            if (!isEnd && size > 0 && palette.valueFor(0).block === Blocks.AIR) {
                if (sections == 0) return true
                if (surfaceLike) score++
            }

            if (surfaceLike) {
                if (size > 1 && palette.valueFor(1).block in SECOND_ENTRY) score++
                if (size > 2 && palette.valueFor(2).block in THIRD_ENTRY) score++
            }

            if (score >= 2) votes++
            sections++
        }

        return sections > 0 && votes * 100 >= sections * VOTE_PERCENT
    }

    private fun countUsedEntries(
        storage: BitStorage,
        size: Int,
    ): Int {
        if (usedEntries.size < size) usedEntries = BooleanArray(size)
        val flags = usedEntries
        java.util.Arrays.fill(flags, 0, size, false)

        storage.getAll { id -> if (id in 0 until size) flags[id] = true }

        var used = 0
        for (i in 0 until size) {
            if (flags[i]) used++
        }
        return used
    }

    private fun hasSettledFlow(chunk: LevelChunk): Boolean {
        val sections = chunk.sections

        for (section in sections) {
            if (section.hasOnlyAir()) continue
            if (!section.maybeHas(FLOWING_FLUID)) continue

            for (x in 0..15) {
                for (y in 0..15) {
                    for (z in 0..15) {
                        val fluid = section.getBlockState(x, y, z).fluidState
                        if (!fluid.isEmpty && !fluid.isSource) return true
                    }
                }
            }
        }

        return false
    }

    /** Dates [chunk] by what it holds; undated land is tried again when it next arrives. */
    private fun date(
        chunk: LevelChunk,
        key: Long,
    ) {
        val era = runCatching { ChunkEraScan.date(chunk) }.getOrDefault(ChunkEra.UNKNOWN)
        if (era !in 1 until ERA_CODES) return
        statEras[era]++
        eras.put(key, era.toByte())
        dirty = true
        changes++
    }

    private fun debugLines(): List<String> {
        val dimension = syncedLevel?.let { ChunkEraScan.dimensionOf(it) } ?: ChunkEra.OVERWORLD
        val dated = (1 until ERA_CODES).joinToString(" ") { "${ChunkEra.name(it, dimension)}=${statEras[it]}" }
        return listOf(
            "NewChunks  loaded=$statLoaded palette=$statPaletteNew/$statPaletteOld liquid=$statLiquidNew",
            "fluidOld=$statFluidOld  flow=$statFlow  vetoed=$statVetoed  noSource=$statNoSource",
            "age: linear ${statSignals[0]}/${statSignals[1]} hash ${statSignals[2]}/${statSignals[3]} biome ${statSignals[4]}/${statSignals[5]}",
            "dated: $dated",
            "new=${newChunks.size} (vote ${voteNew.size})  old=${oldChunks.size}  dated=${eras.size}  edges=${edges.edges.size}",
            "visible=${layers.joinToString("/") { it.visible.size.toString() }}  drawn=$statDrawn",
            "saved as ${storeKey ?: "-"}${if (dirty) " *" else ""}",
        )
    }

    private fun markNew(key: Long) {
        newChunks.add(key)
        edges.readNew(key)
        dirty = true
        changes++
        if (notify.value && !drawsVote()) chatNew(key)
    }

    private fun showNew(key: Long) {
        voteNew.add(key)
        dirty = true
        if (notify.value && drawsVote()) chatNew(key)
    }

    private fun chatNew(key: Long) {
        CommandManager.chat("§dNew chunk §7at §f${(key shr 32).toInt() shl 4}§7, §f${key.toInt() shl 4}")
    }

    /** Whether Vote's new chunks are drawn rather than Age's. */
    private fun drawsVote(): Boolean = paletteScan.value && paletteMode.current == MODE_VOTE

    private fun drawnNew(): LongOpenHashSet = if (drawsVote()) voteNew else newChunks

    private fun markOld(key: Long) {
        oldChunks.add(key)
        dirty = true
        changes++
    }

    /**
     * Matches the sets to [level]'s server and dimension, saving the old ones and reading the new, so nothing is lost
     * by a relog or a portal.
     */
    private fun sync(level: Level?) {
        if (level == null || level === syncedLevel) return
        syncedLevel = level

        val server = ServerStorage.key()
        val dimension = level.dimension().identifier().toString()
        val key = "$server|$dimension"
        if (key == storeKey) return

        leaveEdges()
        persist(wait = false)
        forget()
        storeKey = key
        storeFile = NewChunksFile.of(server, dimension)
        if (save.value) readStore()
    }

    /** Adds what the file holds to the sets. */
    private fun readStore() {
        val file = storeFile ?: return
        storeRead = true
        // A save of this file may still be queued from an earlier visit.
        ServerStorage.flush()
        val data = NewChunksFile.read(file) ?: return
        // A chunk keeps the kind it was first given.
        for (key in data.fresh) if (!oldChunks.contains(key)) newChunks.add(key)
        for (key in data.old) if (!newChunks.contains(key)) oldChunks.add(key)
        for (i in data.eraKeys.indices) if (!eras.containsKey(data.eraKeys[i])) eras.put(data.eraKeys[i], data.eraCodes[i])
        for (key in data.edges) if (!newChunks.contains(key)) edges.edges.add(key)
        for (key in data.voted) voteNew.add(key)
        changes++
        visibleStale = true
    }

    /** Hands the sets to the writer thread as copies; [wait] holds the client until it is written, for a quit. */
    private fun persist(wait: Boolean) {
        saveTicks = 0
        val file = storeFile ?: return
        if (!dirty || !save.value) return
        // Save was off when this dimension was entered: take in the file first rather than write over it.
        if (!storeRead) readStore()
        dirty = false

        val dated: LongSet = eras.keys
        val eraKeys = dated.toLongArray()
        val eraCodes = ByteArray(eraKeys.size) { eras.get(eraKeys[it]) }
        val data = NewChunksFile.Data(newChunks.toLongArray(), oldChunks.toLongArray(), eraKeys, eraCodes, edges.edges.toLongArray(), voteNew.toLongArray())
        val cap = maxSaved.value
        val x = centerX
        val z = centerZ
        val task = ServerStorage.submit { NewChunksFile.write(file, data, cap, x, z) }
        if (wait) ServerStorage.await(task)
    }

    /** Drops the sets from memory; the file stays. */
    private fun forget() {
        newChunks = LongOpenHashSet()
        oldChunks = LongOpenHashSet()
        eras = Long2ByteOpenHashMap()
        voteNew = LongOpenHashSet()
        edges = FlightEdges()
        storeKey = null
        storeFile = null
        storeRead = false
        dirty = false
        changes++
        clearVisible()
        statLoaded = 0
        statPaletteNew = 0
        statPaletteOld = 0
        statLiquidNew = 0
        statFluidOld = 0
        statDrawn = 0
        statFlow = 0
        statVetoed = 0
        statNoSource = 0
        statEras.fill(0)
        statSignals.fill(0)
    }

    private fun clearVisible() {
        for (layer in layers) {
            layer.visible.clear()
            layer.clearFrame()
        }
        visibleStale = true
    }

    /** Forgets the chunks tracked in the dimension you are in, saved ones too; how many new ones there were. */
    fun clear(): Int {
        sync(mc.level)
        val count = newChunks.size
        val key = storeKey
        val file = storeFile
        forget()
        storeKey = key
        storeFile = file
        storeRead = true
        file?.let { ServerStorage.submit { it.delete() } }
        return count
    }

    /** New chunks tracked in the dimension you are in, as Palette Mode draws them. */
    fun count(): Int {
        sync(mc.level)
        return drawnNew().size
    }

    /** Old chunks tracked in the dimension you are in. */
    fun oldCount(): Int {
        sync(mc.level)
        return oldChunks.size
    }

    // ---- Reading what was found, for TrailFinder, TrailFollower and others; client thread only ----

    /** What is known of chunk [cx], [cz] in the dimension you are in: [STATE_NEW], [STATE_OLD] or [STATE_UNSEEN]. */
    fun state(
        cx: Int,
        cz: Int,
    ): Int {
        sync(mc.level)
        val key = chunkKey(cx, cz)
        return when {
            newChunks.contains(key) -> STATE_NEW
            oldChunks.contains(key) -> STATE_OLD
            else -> STATE_UNSEEN
        }
    }

    /** Whether chunk [cx], [cz] reads old only because the server made it around you on an earlier pass, unsent. */
    fun isOwnEdge(
        cx: Int,
        cz: Int,
    ): Boolean {
        sync(mc.level)
        val key = chunkKey(cx, cz)
        return ownEdges.value && oldChunks.contains(key) && edges.edges.contains(key)
    }

    /** The [ChunkEra] code of chunk [cx], [cz], or [ChunkEra.UNKNOWN] when it is not dated. */
    fun era(
        cx: Int,
        cz: Int,
    ): Int {
        sync(mc.level)
        return eras.get(chunkKey(cx, cz)).toInt()
    }

    /** `server|dimension` the sets belong to, or null before any world. */
    fun store(): String? {
        sync(mc.level)
        return storeKey
    }

    /** Whether old chunks are known: Age keeps them while Palette Scan is on, whatever Palette Mode draws. */
    fun keepsOld(): Boolean = paletteScan.value

    /**
     * Copies the new and old chunks within [radius] of [cx], [cz] into [fresh] and [old], keyed by [chunkKey]. Returns
     * their `server|dimension`, or null when nothing is tracked. Leaves out your own flight's edges ([isOwnEdge]).
     */
    fun copyAround(
        cx: Int,
        cz: Int,
        radius: Int,
        fresh: LongOpenHashSet,
        old: LongOpenHashSet,
    ): String? {
        sync(mc.level)
        fresh.clear()
        old.clear()
        val key = storeKey ?: return null
        copyNear(newChunks, cx, cz, radius, fresh, null)
        copyNear(oldChunks, cx, cz, radius, old, if (ownEdges.value) edges.edges else null)
        return key
    }

    private fun copyNear(
        source: LongOpenHashSet,
        cx: Int,
        cz: Int,
        radius: Int,
        into: LongOpenHashSet,
        skip: LongSet?,
    ) {
        val iterator = source.iterator()
        while (iterator.hasNext()) {
            val key = iterator.nextLong()
            if (kotlin.math.abs((key shr 32).toInt() - cx) > radius || kotlin.math.abs(key.toInt() - cz) > radius) continue
            if (skip == null || !skip.contains(key)) into.add(key)
        }
    }

    /** Keeps the edges of your flight up to date as you move: see [FlightEdges]. */
    private fun trackEdges() {
        val on = ownEdges.value
        if (on != edgesOn) {
            edgesOn = on
            if (!on) leaveEdges()
            changes++
        }
        if (!on || ServerQueue.inQueue) return
        if (edges.moved(centerX, centerZ, edgeReach(), newChunks, oldChunks)) dirty = true
    }

    /** How far around you the server builds land that reads old later: past the larger radius it gave, or else yours. */
    private fun edgeReach(): Int {
        val told = maxOf(loginRadius, cacheRadius)
        return (if (told > 0) told else mc.options.effectiveRenderDistance) + FlightEdges.BEYOND_VIEW
    }

    /** Everything still pending is left behind at once: a change of dimension, a disconnect, or tracking turned off. */
    private fun leaveEdges() {
        if (edges.leftAll(newChunks, oldChunks)) dirty = true
    }

    override fun onDisable() {
        leaveEdges()
        persist(wait = false)
        clearVisible()
        if (keepOnDisable.value) return

        forget()
        syncedLevel = null
    }

    override fun onReset(reason: ResetReason) {
        if (reason == ResetReason.RESPAWN) return
        if (reason == ResetReason.DISCONNECT) {
            leaveEdges()
            loginRadius = 0
            cacheRadius = 0
        }
        persist(wait = reason == ResetReason.DISCONNECT)
        syncedLevel = null
        clearVisible()
        if (reason == ResetReason.DISCONNECT) forget()
    }

    private fun centerX(key: Long): Double = ((key shr 32).toInt() shl 4) + 8.0

    private fun centerZ(key: Long): Double = (key.toInt() shl 4) + 8.0

    companion object {
        /** [state]'s answers. */
        const val STATE_UNSEEN = 0
        const val STATE_NEW = 1
        const val STATE_OLD = 2

        /** The chunk key every reader shares: x in the high half, z in the low half. */
        fun chunkKey(
            cx: Int,
            cz: Int,
        ): Long = cx.toLong() shl 32 or (cz.toLong() and 0xFFFFFFFFL)

        private const val PAGE_DETECT = "Detect"
        private const val PAGE_RENDER = "Render"
        private const val PAGE_MISC = "Misc"

        private const val MODE_AGE = "Age"
        private const val MODE_VOTE = "Vote"

        private const val SINCE_PALE = "1.21.4"
        private const val SINCE_SULFUR = "26.2"
        private const val SINCE_DAPPLED = "26.3"

        /** Marker layers, in the order they claim a chunk and the render budget. */
        private const val L_NEW = 0
        private const val L_RECENT = 1
        private const val L_LEGACY = 2
        private const val L_OLD = 3
        private const val LAYERS = 4

        /** One past the highest [ChunkEra] code. */
        private const val ERA_CODES = ChunkEra.DAPPLED + 1

        private const val CHUNK_DIAGONAL = 11.4

        private const val REFRESH_TICKS = 5

        /** 30 seconds between saves while chunks are being found. */
        private const val SAVE_TICKS = 600

        private const val VOTE_PERCENT = 51

        private val SECOND_ENTRY = setOf(Blocks.WATER, Blocks.STONE, Blocks.GRASS_BLOCK, Blocks.SNOW_BLOCK)

        private val THIRD_ENTRY = setOf(Blocks.SNOW_BLOCK, Blocks.DIRT, Blocks.POWDER_SNOW)

        private val SEARCH_DIRS =
            arrayOf(
                Direction.EAST,
                Direction.NORTH,
                Direction.WEST,
                Direction.SOUTH,
                Direction.UP,
            )

        private val FLOWING_FLUID =
            Predicate<BlockState> { state ->
                val fluid = state.fluidState
                !fluid.isEmpty && !fluid.isSource
            }
    }
}
