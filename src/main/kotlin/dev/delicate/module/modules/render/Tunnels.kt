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
import dev.delicate.render.BoxStyle
import dev.delicate.render.FrustumState
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import kotlin.math.abs

/** Finds tunnels people have dug. */
class Tunnels :
    Module(
        name = "Tunnels",
        description = "Marks 1x2 tunnels dug by players",
        category = Category.RENDER,
    ) {
    private val range = int("Range", "How far to look, in blocks", 64, 16, 160)
    private val minLength = int("Min Length", "Shortest straight run that counts as a tunnel", 5, 3, 16)
    private val shapeOverride = enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for these boxes, or the client's own")
    private val tunnelColor = color("Color", default = ModColor(255, 170, 40, 200))

    /** Per chunk: runs packed as x, y, z, axis, length. */
    private val runsByChunk = Long2ObjectOpenHashMap<IntArray>()

    /** Chunks scanned with nothing found, so they are not queued again every move. */
    private val scannedEmpty = LongOpenHashSet()

    private val queue = LongArrayList()
    private val queued = LongOpenHashSet()
    private var queueIndex = 0

    private var lastChunkX = Int.MIN_VALUE
    private var lastChunkZ = Int.MIN_VALUE

    // Scratch for the chunk being scanned.
    private var level: Level? = null
    private var chunk: LevelChunk? = null
    private var chunkMinX = 0
    private var chunkMinZ = 0
    private var minY = 0
    private val probe = BlockPos.MutableBlockPos()
    private val found = IntArrayList()

    override fun onRegister() {
        // A new minimum changes what counts as a tunnel, so every chunk is looked at again.
        watch(minLength) {
            runsByChunk.clear()
            scannedEmpty.clear()
            lastChunkX = Int.MIN_VALUE
        }
    }

    override fun onEnable() {
        clear()

        onEvent<ChunkLoadEvent> { event ->
            val pos = event.chunk.pos
            if (!inRange(pos.x, pos.z)) return@onEvent
            enqueue(pos.x, pos.z)
            for ((dx, dz) in NEIGHBOURS) {
                if (runsByChunk.containsKey(key(pos.x + dx, pos.z + dz)) || scannedEmpty.contains(key(pos.x + dx, pos.z + dz))) {
                    enqueue(pos.x + dx, pos.z + dz)
                }
            }
        }

        onEvent<ChunkUnloadEvent> { event ->
            val k = key(event.chunk.pos.x, event.chunk.pos.z)
            runsByChunk.remove(k)
            scannedEmpty.remove(k)
        }

        onEvent<BlockUpdateEvent> { event ->
            val cx = event.pos.x shr 4
            val cz = event.pos.z shr 4
            enqueue(cx, cz)
            // A wall on the chunk's edge belongs to a tunnel in the next chunk as well.
            val lx = event.pos.x and 15
            val lz = event.pos.z and 15
            if (lx == 0) enqueue(cx - 1, cz)
            if (lx == 15) enqueue(cx + 1, cz)
            if (lz == 0) enqueue(cx, cz - 1)
            if (lz == 15) enqueue(cx, cz + 1)
        }

        onEvent<TickEvent> {
            val player = mc.player ?: return@onEvent
            val cx = player.chunkPosition().x
            val cz = player.chunkPosition().z
            if (cx != lastChunkX || cz != lastChunkZ) {
                lastChunkX = cx
                lastChunkZ = cz
                queueAround(cx, cz)
            }
            drain()
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES || runsByChunk.isEmpty()) return@onEvent
            val camPos = event.ctx.gameRenderer().mainCamera().position()
            val limit = range.value.toDouble()
            val limitSq = limit * limit
            val shape = BoxStyle.shapeFor(shapeOverride.value)
            val rgb = tunnelColor.value.rgb
            val alpha = tunnelColor.value.a / 255f

            event.ctx.draw {
                for (runs in runsByChunk.values) {
                    var i = 0
                    while (i < runs.size) {
                        val x = runs[i]
                        val y = runs[i + 1]
                        val z = runs[i + 2]
                        val alongX = runs[i + 3] == AXIS_X
                        val length = runs[i + 4]
                        i += RUN_INTS

                        val box =
                            if (alongX) {
                                AABB(x.toDouble(), y.toDouble(), z.toDouble(), x + length.toDouble(), y + 2.0, z + 1.0)
                            } else {
                                AABB(x.toDouble(), y.toDouble(), z.toDouble(), x + 1.0, y + 2.0, z + length.toDouble())
                            }
                        val distanceSq = box.center.distanceToSqr(camPos)
                        if (distanceSq > limitSq || !FrustumState.isVisible(box)) continue
                        BoxStyle.draw(this, box, rgb, alpha * BoxStyle.fade(distanceSq, limitSq), shape)
                    }
                }
            }
        }
    }

    override fun onDisable() = clear()

    override fun onReset(reason: ResetReason) = clear()

    private fun clear() {
        runsByChunk.clear()
        scannedEmpty.clear()
        queue.clear()
        queued.clear()
        queueIndex = 0
        lastChunkX = Int.MIN_VALUE
        lastChunkZ = Int.MIN_VALUE
        level = null
        chunk = null
    }

    private fun radius(): Int = (range.value shr 4) + 1

    private fun inRange(
        cx: Int,
        cz: Int,
    ): Boolean {
        val r = radius()
        return abs(cx - lastChunkX) <= r && abs(cz - lastChunkZ) <= r
    }

    /** Queues unscanned chunks around ([cx], [cz]), nearest first, and drops ones left far behind. */
    private fun queueAround(
        cx: Int,
        cz: Int,
    ) {
        val r = radius()
        val keep = r + 1
        val results = runsByChunk.keys.iterator()
        while (results.hasNext()) if (isFar(results.nextLong(), cx, cz, keep)) results.remove()
        val empties = scannedEmpty.iterator()
        while (empties.hasNext()) if (isFar(empties.nextLong(), cx, cz, keep)) empties.remove()
        for (ring in 0..r) {
            for (dx in -ring..ring) {
                for (dz in -ring..ring) {
                    if (maxOf(abs(dx), abs(dz)) != ring) continue
                    val k = key(cx + dx, cz + dz)
                    if (!runsByChunk.containsKey(k) && !scannedEmpty.contains(k)) enqueue(cx + dx, cz + dz)
                }
            }
        }
    }

    private fun isFar(
        k: Long,
        cx: Int,
        cz: Int,
        keep: Int,
    ): Boolean = abs(keyX(k) - cx) > keep || abs(keyZ(k) - cz) > keep

    private fun enqueue(
        cx: Int,
        cz: Int,
    ) {
        val k = key(cx, cz)
        if (queued.add(k)) queue.add(k)
    }

    /** Scans queued chunks until the tick's budget runs out; always makes progress. */
    private fun drain() {
        if (queueIndex >= queue.size) {
            queue.clear()
            queued.clear()
            queueIndex = 0
            return
        }
        val world = mc.level ?: return
        val start = System.nanoTime()
        var scanned = 0
        while (queueIndex < queue.size) {
            if (scanned > 0 && System.nanoTime() - start > SCAN_BUDGET_NANOS) break
            val k = queue.getLong(queueIndex++)
            queued.remove(k)
            val cx = keyX(k)
            val cz = keyZ(k)
            if (!inRange(cx, cz)) continue
            val target = world.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) ?: continue
            scan(world, target)
            scanned++
        }
    }

    private fun scan(
        world: Level,
        target: LevelChunk,
    ) {
        level = world
        chunk = target
        chunkMinX = target.pos.minBlockX
        chunkMinZ = target.pos.minBlockZ
        minY = target.minY
        found.clear()

        val sections = target.sections
        val length = minLength.value
        for (index in sections.indices) {
            if (sections[index].hasOnlyAir()) continue
            val baseY = minY + (index shl 4)
            for (y in baseY until baseY + 16) {
                for (local in 0 until 16) {
                    scanLine(chunkMinX + local, y, chunkMinZ, alongX = false, length)
                    scanLine(chunkMinX, y, chunkMinZ + local, alongX = true, length)
                }
            }
        }

        val k = key(target.pos.x, target.pos.z)
        if (found.isEmpty) {
            runsByChunk.remove(k)
            scannedEmpty.add(k)
        } else {
            runsByChunk.put(k, found.toIntArray())
            scannedEmpty.remove(k)
        }
        level = null
        chunk = null
    }

    /**
     * Walks one line of the chunk along its axis, reaching [length] - 1 blocks past each edge so a tunnel crossing the
     * border is judged by its whole length.
     */
    private fun scanLine(
        startX: Int,
        y: Int,
        startZ: Int,
        alongX: Boolean,
        length: Int,
    ) {
        val reach = length - 1
        var runStart = Int.MIN_VALUE
        for (step in -reach..15 + reach + 1) {
            val open = step <= 15 + reach && isCorridor(if (alongX) startX + step else startX, y, if (alongX) startZ else startZ + step, alongX)
            if (open) {
                if (runStart == Int.MIN_VALUE) runStart = step
                continue
            }
            if (runStart == Int.MIN_VALUE) continue
            val runEnd = step - 1
            if (runEnd - runStart + 1 >= length) {
                val from = maxOf(runStart, 0)
                val to = minOf(runEnd, 15)
                if (from <= to) {
                    found.add(if (alongX) startX + from else startX)
                    found.add(y)
                    found.add(if (alongX) startZ else startZ + from)
                    found.add(if (alongX) AXIS_X else AXIS_Z)
                    found.add(to - from + 1)
                }
            }
            runStart = Int.MIN_VALUE
        }
    }

    /** A two-high gap with solid floor, ceiling and both walls across [alongX]'s direction. */
    private fun isCorridor(
        x: Int,
        y: Int,
        z: Int,
        alongX: Boolean,
    ): Boolean {
        if (!state(x, y, z).isAir || !state(x, y + 1, z).isAir) return false
        if (!solid(x, y - 1, z) || !solid(x, y + 2, z)) return false
        val wx = if (alongX) 0 else 1
        val wz = if (alongX) 1 else 0
        return solid(x - wx, y, z - wz) &&
            solid(x + wx, y, z + wz) &&
            solid(x - wx, y + 1, z - wz) &&
            solid(x + wx, y + 1, z + wz)
    }

    private fun solid(
        x: Int,
        y: Int,
        z: Int,
    ): Boolean = state(x, y, z).isSolidRender

    /** Reads the scanned chunk's sections directly, and anything outside it from the level. */
    private fun state(
        x: Int,
        y: Int,
        z: Int,
    ): BlockState {
        val current = chunk!!
        val lx = x - chunkMinX
        val lz = z - chunkMinZ
        if (lx in 0..15 && lz in 0..15) {
            val index = (y - minY) shr 4
            val sections = current.sections
            if (y >= minY && index < sections.size) return sections[index].getBlockState(lx, y and 15, lz)
        }
        return level!!.getBlockState(probe.set(x, y, z))
    }

    private fun key(
        cx: Int,
        cz: Int,
    ): Long = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

    private fun keyX(k: Long): Int = (k shr 32).toInt()

    private fun keyZ(k: Long): Int = k.toInt()

    private companion object {
        const val AXIS_X = 0
        const val AXIS_Z = 1
        const val RUN_INTS = 5
        const val SCAN_BUDGET_NANOS = 3_000_000L

        val NEIGHBOURS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
    }
}
