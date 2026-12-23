package dev.delicate.module.modules.render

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
import dev.delicate.render.Appear
import dev.delicate.render.BoxStyle
import dev.delicate.render.FrustumState
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.render.effect.GlowPanels
import dev.delicate.render.scaleAround
import dev.delicate.util.input.Keys
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/** Results are kept per chunk and only rescanned when something can have changed. */
class HoleESP :
    Module(
        name = "HoleESP",
        description = "Highlights safe holes",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    private val page = pages(PAGE_GENERAL, PAGE_RENDER, PAGE_COLORS)

    val radius = int("Radius", "How far out to scan, in blocks", default = 32, min = 1, max = 512).on(page, PAGE_GENERAL)
    val renderDistance = int("Render Distance", "How far to draw them; 0 follows the scan radius", 0, 0, 512).on(page, PAGE_GENERAL)

    val singles = bool("Singles", "One-block holes", true).on(page, PAGE_GENERAL)
    val doubles = bool("Doubles", "Two-block holes, the ones worth citing into", true).on(page, PAGE_GENERAL)

    val bedrock = bool("Bedrock Holes", "Holes walled entirely in bedrock", true).on(page, PAGE_GENERAL)
    val obsidian = bool("Obsidian Holes", "Holes walled entirely in obsidian", true).on(page, PAGE_GENERAL)
    val mixed = bool("Mixed Holes", "Holes with both", true).on(page, PAGE_GENERAL)
    val hideOwn = bool("Hide Own", "Do not draw the hole you are standing in", true).on(page, PAGE_GENERAL)

    val style =
        enum(
            "Style",
            listOf(STYLE_GLOW, STYLE_BOX),
            0,
            "Glow: a crisp neon outline on the floor with a soft halo, and light fading up the walls. Box: the client's box style",
        ).on(page, PAGE_RENDER)
    val height = float("Height", "How tall the marker stands in the hole; with Glow, how far the light climbs", 0.3f, 0.05f, 1f).on(page, PAGE_RENDER)
    val shapeOverride = enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for these boxes, or the client's own").on(page, PAGE_RENDER) { !glowing }
    val glowWidth = float("Glow Width", "How far the halo spreads from the outline, in blocks", 0.08f, 0.02f, 0.3f).on(page, PAGE_RENDER) { glowing }
    val curtain = float("Curtain", "How strongly the light climbs the walls", 0.6f, 0f, 1f).on(page, PAGE_RENDER) { glowing }
    val additive =
        bool("Additive", "Light adds up where it overlaps: brightest on dark ground. Off keeps it readable on snow and sand", true)
            .on(page, PAGE_RENDER) { glowing }
    val breathe = bool("Breathe", "A slow pulse through the light", true).on(page, PAGE_RENDER) { glowing }

    val bedrockColor = color("Bedrock Color", default = ModColor(80, 255, 120, 190)).on(page, PAGE_COLORS)
    val obsidianColor = color("Obsidian Color", default = ModColor(255, 85, 85, 190)).on(page, PAGE_COLORS)
    val mixedColor = color("Mixed Color", default = ModColor(255, 210, 70, 190)).on(page, PAGE_COLORS)

    private val glowing: Boolean get() = style.current == STYLE_GLOW

    private val panels = GlowPanels()

    private val appear = Appear()

    /** Per chunk: x, y, z, material, axis for every hole, or [NO_HOLES] once scanned clean. */
    private val holes = Long2ObjectOpenHashMap<IntArray>()

    private val pending = LongArrayList()
    private val queued = LongOpenHashSet()
    private var pendingIndex = 0

    private val scratch = IntArrayList(64)
    private val seen = LongOpenHashSet()
    private val cursor = BlockPos.MutableBlockPos()

    private var centerX = Int.MIN_VALUE
    private var centerZ = Int.MIN_VALUE
    private var ringMax = -1
    private var lastRadius = -1

    /** Player Y the current band was scanned around. */
    private var scanY = Int.MIN_VALUE

    private val floorPredicate = { state: BlockState -> state.`is`(Blocks.BEDROCK) || state.`is`(Blocks.OBSIDIAN) }

    override fun onEnable() {
        onEvent<TickEvent> {
            val world = mc.level ?: return@onEvent
            val player = mc.player ?: return@onEvent

            val cx = player.blockX shr 4
            val cz = player.blockZ shr 4
            val r = radius.value

            if (cx != centerX || cz != centerZ || r != lastRadius) {
                centerX = cx
                centerZ = cz
                lastRadius = r
                ringMax = (r shr 4) + 1
                refreshCoverage()
            }

            val py = player.blockY
            if (scanY == Int.MIN_VALUE || abs(py - scanY) > REBAND_BLOCKS) {
                scanY = py
                enqueueAll()
            }

            advance(world)
        }

        onEvent<BlockUpdateEvent> { event ->
            if (scanY == Int.MIN_VALUE) return@onEvent
            val y = event.pos.y
            if (y < scanY - BAND_DOWN - 1 || y > scanY + BAND_UP + 1) return@onEvent

            val cx = event.pos.x shr 4
            val cz = event.pos.z shr 4
            if (!inRange(cx, cz)) return@onEvent
            enqueue(chunkKey(cx, cz))

            // A wall of a hole in the neighbouring chunk may sit on this side of the border.
            val lx = event.pos.x and 15
            val lz = event.pos.z and 15
            if (lx == 0) enqueue(chunkKey(cx - 1, cz))
            if (lx == 15) enqueue(chunkKey(cx + 1, cz))
            if (lz == 0) enqueue(chunkKey(cx, cz - 1))
            if (lz == 15) enqueue(chunkKey(cx, cz + 1))
        }

        onEvent<ChunkLoadEvent> { event ->
            val pos = event.chunk.pos
            if (inRange(pos.x, pos.z)) enqueue(chunkKey(pos.x, pos.z))
        }

        onEvent<ChunkUnloadEvent> { event ->
            val pos = event.chunk.pos
            holes.remove(chunkKey(pos.x, pos.z))
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            if (holes.isEmpty()) return@onEvent
            drawHoles(event)
        }
    }

    private fun drawHoles(event: RenderWorldEvent) {
        val player = mc.player ?: return

        val limit = (if (renderDistance.value > 0) renderDistance.value else radius.value).toDouble()
        val limitSq = limit * limit
        val eye = player.eyePosition
        val standing = player.blockPosition().asLong()
        val shape = BoxStyle.shapeFor(shapeOverride.value)
        val tall = height.value.toDouble()
        val glow = glowing && GlowPanels.available
        val camera = event.ctx.gameRenderer().mainCamera().position()
        val light = if (breathe.value) (0.82 + 0.18 * sin(System.nanoTime() / 1.0e9 * 1.6)).toFloat() else 1f
        if (glow) panels.reset(camera.x, camera.y, camera.z)

        appear.beginFrame()
        seen.clear()

        event.ctx.draw {
            for (found in holes.values) {
                var i = 0
                while (i < found.size) {
                    val x = found[i]
                    val y = found[i + 1]
                    val z = found[i + 2]
                    val material = found[i + 3]
                    val axis = found[i + 4]
                    i += RECORD

                    if (!wanted(material, axis)) continue

                    val box =
                        AABB(
                            x.toDouble(),
                            y.toDouble(),
                            z.toDouble(),
                            x + if (axis == AXIS_X) 2.0 else 1.0,
                            y + tall,
                            z + if (axis == AXIS_Z) 2.0 else 1.0,
                        )

                    val distanceSq = box.center.distanceToSqr(eye)
                    if (distanceSq > limitSq) continue
                    if (!FrustumState.isVisible(box)) continue

                    if (hideOwn.value && covers(x, y, z, axis, standing)) continue

                    val key = BlockPos.asLong(x, y, z)
                    seen.add(key)

                    val grow = appear.factor(key)
                    val colour = colorOf(material)
                    val strength = colour.a / 255f * BoxStyle.fade(distanceSq, limitSq) * grow

                    if (glow) {
                        glowHole(box.scaleAround(grow), colour.rgb, strength * light)
                    } else {
                        BoxStyle.draw(this, box.scaleAround(grow), colour.rgb, strength, shape)
                    }
                }
            }
        }
        if (glow) panels.submit(event.ctx.submitNodeCollector(), event.ctx.poseStack(), additive.value, depthTested = false)

        appear.retain(seen)
    }

    /** A neon outline on the floor with its halo, and light climbing the walls from it. */
    private fun glowHole(
        box: AABB,
        rgb: Int,
        strength: Float,
    ) {
        val alpha = (255f * strength).toInt().coerceIn(0, 255)
        if (alpha < 2) return
        panels.outline(box.minX, box.minZ, box.maxX, box.maxZ, box.minY, glowWidth.value, (alpha shl 24) or rgb)
        val wall = (alpha * curtain.value).toInt()
        if (wall > 1) panels.curtain(box.minX, box.minZ, box.maxX, box.maxZ, box.minY, box.maxY - box.minY, (wall shl 24) or rgb)
    }

    /** Whether this hole's material and size are both switched on. */
    private fun wanted(
        material: Int,
        axis: Int,
    ): Boolean {
        if (axis == AXIS_NONE && !singles.value) return false
        if (axis != AXIS_NONE && !doubles.value) return false

        return when (material) {
            TYPE_BEDROCK -> bedrock.value
            TYPE_OBSIDIAN -> obsidian.value
            else -> mixed.value
        }
    }

    private fun colorOf(material: Int) = when (material) {
        TYPE_BEDROCK -> bedrockColor.value
        TYPE_OBSIDIAN -> obsidianColor.value
        else -> mixedColor.value
    }

    /** True when [standing] is one of the columns this hole occupies. */
    private fun covers(
        x: Int,
        y: Int,
        z: Int,
        axis: Int,
        standing: Long,
    ): Boolean {
        if (BlockPos.asLong(x, y, z) == standing) return true
        return when (axis) {
            AXIS_X -> BlockPos.asLong(x + 1, y, z) == standing
            AXIS_Z -> BlockPos.asLong(x, y, z + 1) == standing
            else -> false
        }
    }

    override fun onDisable() = clear()

    override fun onReset(reason: ResetReason) = clear()

    private fun clear() {
        appear.clear()
        seen.clear()
        holes.clear()
        pending.clear()
        queued.clear()
        pendingIndex = 0
        centerX = Int.MIN_VALUE
        centerZ = Int.MIN_VALUE
        ringMax = -1
        lastRadius = -1
        scanY = Int.MIN_VALUE
    }

    private fun inRange(
        cx: Int,
        cz: Int,
    ): Boolean = ringMax >= 0 && max(abs(cx - centerX), abs(cz - centerZ)) <= ringMax

    private fun enqueue(key: Long) {
        if (queued.add(key)) pending.add(key)
    }

    /** Drops results that fell out of range and queues chunks that came into it. */
    private fun refreshCoverage() {
        val iterator = holes.keys.iterator()
        while (iterator.hasNext()) {
            val key = iterator.nextLong()
            if (!inRange((key shr 32).toInt(), key.toInt())) iterator.remove()
        }

        forEachInRange { key -> if (!holes.containsKey(key)) enqueue(key) }
    }

    private fun enqueueAll() {
        pending.clear()
        queued.clear()
        pendingIndex = 0
        forEachInRange { key -> enqueue(key) }
    }

    /** Nearest ring first, so what is around the player is refreshed before the edge. */
    private inline fun forEachInRange(action: (Long) -> Unit) {
        for (ring in 0..ringMax) {
            if (ring == 0) {
                action(chunkKey(centerX, centerZ))
                continue
            }
            for (dx in -ring..ring) {
                action(chunkKey(centerX + dx, centerZ - ring))
                action(chunkKey(centerX + dx, centerZ + ring))
            }
            for (dz in -ring + 1..ring - 1) {
                action(chunkKey(centerX - ring, centerZ + dz))
                action(chunkKey(centerX + ring, centerZ + dz))
            }
        }
    }

    private fun advance(world: Level) {
        if (pendingIndex >= pending.size) {
            pending.clear()
            queued.clear()
            pendingIndex = 0
            return
        }

        val start = System.nanoTime()
        var scanned = 0

        while (pendingIndex < pending.size) {
            if (scanned > 0 && System.nanoTime() - start > BUDGET_NANOS) break

            val key = pending.getLong(pendingIndex)
            pendingIndex++
            queued.remove(key)

            val cx = (key shr 32).toInt()
            val cz = key.toInt()
            if (!inRange(cx, cz)) continue

            val chunk = world.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) ?: continue
            holes.put(key, scanChunk(world, chunk as LevelChunk))
            scanned++
        }
    }

    private fun mayContainHole(
        world: Level,
        chunk: LevelChunk,
    ): Boolean {
        val sections = chunk.sections
        val minIndex = world.getSectionIndex(scanY - BAND_DOWN - 1)
        val maxIndex = world.getSectionIndex(scanY + BAND_UP + 1)

        for (i in minIndex..maxIndex) {
            if (i < 0 || i >= sections.size) continue
            val section = sections[i]
            if (section.hasOnlyAir()) continue
            if (section.maybeHas(floorPredicate)) return true
        }
        return false
    }

    private fun scanChunk(
        world: Level,
        chunk: LevelChunk,
    ): IntArray {
        if (!mayContainHole(world, chunk)) return NO_HOLES

        scratch.clear()

        val startX = chunk.pos.getMinBlockX()
        val startZ = chunk.pos.getMinBlockZ()
        val minY = max(world.minY + 1, scanY - BAND_DOWN)
        val maxY = scanY + BAND_UP

        for (x in startX..startX + 15) {
            for (z in startZ..startZ + 15) {
                for (y in minY..maxY) {
                    if (!isStandable(world, chunk, x, y, z)) continue

                    val floor = classify(stateAt(world, chunk, x, y - 1, z))
                    if (floor == 0) continue

                    val north = classify(stateAt(world, chunk, x, y, z - 1))
                    val south = classify(stateAt(world, chunk, x, y, z + 1))
                    val east = classify(stateAt(world, chunk, x + 1, y, z))
                    val west = classify(stateAt(world, chunk, x - 1, y, z))

                    val open = (if (north == 0) 1 else 0) + (if (south == 0) 1 else 0) +
                        (if (east == 0) 1 else 0) + (if (west == 0) 1 else 0)

                    if (open == 0) {
                        record(x, y, z, material(floor, north, south, east, west), AXIS_NONE)
                        continue
                    }

                    if (open != 1) continue

                    if (east == 0) tryDouble(world, chunk, x, y, z, 1, 0, floor, north, south, west)
                    if (south == 0) tryDouble(world, chunk, x, y, z, 0, 1, floor, north, east, west)
                }
            }
        }

        return if (scratch.isEmpty) NO_HOLES else scratch.toIntArray()
    }

    /**
     * Records the pair (x,y,z)-(x+dx,y,z+dz) when the far column is standable, floored, and walled
     * on its own three outer sides.
     */
    private fun tryDouble(
        world: Level,
        chunk: LevelChunk,
        x: Int,
        y: Int,
        z: Int,
        dx: Int,
        dz: Int,
        floor: Int,
        wallA: Int,
        wallB: Int,
        wallC: Int,
    ) {
        val nx = x + dx
        val nz = z + dz
        if (!isStandable(world, chunk, nx, y, nz)) return

        val farFloor = classify(stateAt(world, chunk, nx, y - 1, nz))
        if (farFloor == 0) return

        // The far column's three sides that are not the shared opening.
        val farSides =
            if (dx == 1) {
                intArrayOf(
                    classify(stateAt(world, chunk, nx, y, nz - 1)),
                    classify(stateAt(world, chunk, nx, y, nz + 1)),
                    classify(stateAt(world, chunk, nx + 1, y, nz)),
                )
            } else {
                intArrayOf(
                    classify(stateAt(world, chunk, nx - 1, y, nz)),
                    classify(stateAt(world, chunk, nx + 1, y, nz)),
                    classify(stateAt(world, chunk, nx, y, nz + 1)),
                )
            }
        if (farSides.any { it == 0 }) return

        val material =
            material(floor, wallA, wallB, wallC, farFloor, farSides[0], farSides[1], farSides[2])
        record(x, y, z, material, if (dx == 1) AXIS_X else AXIS_Z)
    }

    /** Air to stand in and air for a head, which is what makes a hole a hole. */
    private fun isStandable(
        world: Level,
        chunk: LevelChunk,
        x: Int,
        y: Int,
        z: Int,
    ): Boolean = stateAt(world, chunk, x, y, z).isAir && stateAt(world, chunk, x, y + 1, z).isAir

    private fun record(
        x: Int,
        y: Int,
        z: Int,
        material: Int,
        axis: Int,
    ) {
        scratch.add(x)
        scratch.add(y)
        scratch.add(z)
        scratch.add(material)
        scratch.add(axis)
    }

    /** All bedrock, all obsidian, or a mix — which is what decides whether it is safe. */
    private fun material(vararg blocks: Int): Int {
        var all = 0
        var every = TYPE_OBSIDIAN or TYPE_BEDROCK
        for (block in blocks) {
            all = all or block
            every = every and block
        }
        return when {
            all == TYPE_BEDROCK -> TYPE_BEDROCK
            every == TYPE_OBSIDIAN -> TYPE_OBSIDIAN
            else -> TYPE_MIXED
        }
    }

    /** Reads through the chunk when the block is inside it, which skips the world's chunk lookup on every sample. */
    private fun stateAt(
        world: Level,
        chunk: LevelChunk,
        x: Int,
        y: Int,
        z: Int,
    ): BlockState {
        cursor.set(x, y, z)
        return if ((x shr 4) == chunk.pos.x && (z shr 4) == chunk.pos.z) {
            chunk.getBlockState(cursor)
        } else {
            world.getBlockState(cursor)
        }
    }

    private fun classify(state: BlockState): Int = when {
        state.`is`(Blocks.BEDROCK) -> TYPE_BEDROCK
        state.`is`(Blocks.OBSIDIAN) -> TYPE_OBSIDIAN
        else -> 0
    }

    private fun chunkKey(
        cx: Int,
        cz: Int,
    ): Long = cx.toLong() shl 32 or (cz.toLong() and 0xFFFFFFFFL)

    private companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_RENDER = "Render"
        const val PAGE_COLORS = "Colors"
        const val STYLE_GLOW = "Glow"
        const val STYLE_BOX = "Box"

        /** Blocks below and above the player's feet the scan covers. */
        const val BAND_DOWN = 6
        const val BAND_UP = 4

        /** Vertical movement before the band is re-centred and everything rescanned. */
        const val REBAND_BLOCKS = 2

        /** Scan time per tick. At least one chunk is always processed. */
        const val BUDGET_NANOS = 1_500_000L

        const val TYPE_BEDROCK = 1
        const val TYPE_OBSIDIAN = 2
        const val TYPE_MIXED = 3

        /** Ints per hole in a chunk's record: x, y, z, material, axis. */
        const val RECORD = 5

        const val AXIS_NONE = 0
        const val AXIS_X = 1
        const val AXIS_Z = 2

        val NO_HOLES = IntArray(0)
    }
}
