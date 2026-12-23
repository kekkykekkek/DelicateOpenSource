package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.BoxStyle
import dev.delicate.render.FrustumState
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.input.Keys
import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.core.BlockPos
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB

/** Shows the holes in the bedrock. */
class VoidESP :
    Module(
        name = "VoidESP",
        description = "Marks columns that fall through the bedrock into the void",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val range = int("Range", "How far to look, in blocks", 64, 16, 128)
    val depth = int("Depth", "Layers of the bedrock band that must all be clear", 5, 1, 8)
    val shapeOverride = enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for these boxes, or the client's own")
    val height = float("Height", "How tall to draw the marker", 2f, 0.25f, 8f)
    val voidColor = color("Color", default = ModColor(255, 70, 120, 255))

    /** Packed positions of the lowest clear block in each hole. */
    private val holes = LongArrayList()

    private var ticksSinceScan = 0
    private var lastChunkX = Int.MIN_VALUE
    private var lastChunkZ = Int.MIN_VALUE

    override fun onEnable() {
        ticksSinceScan = RESCAN_TICKS

        onEvent<TickEvent> { maybeRescan() }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            if (holes.isEmpty()) return@onEvent

            val camPos = event.ctx.gameRenderer().mainCamera().position()
            val limit = range.value.toDouble()
            val limitSq = limit * limit
            val shape = BoxStyle.shapeFor(shapeOverride.value)
            val rgb = voidColor.value.rgb
            val alpha = voidColor.value.a / 255f
            val tall = height.value.toDouble()

            event.ctx.draw {
                for (i in 0 until holes.size) {
                    val packed = holes.getLong(i)
                    val pos = BlockPos.of(packed)

                    val box = AABB(pos).setMaxY(pos.y + tall)
                    val distanceSq = box.center.distanceToSqr(camPos)
                    if (distanceSq > limitSq) continue
                    if (!FrustumState.isVisible(box)) continue

                    BoxStyle.draw(this, box, rgb, alpha * BoxStyle.fade(distanceSq, limitSq), shape)
                }
            }
        }
    }

    override fun onDisable() = clear()

    override fun onReset(reason: ResetReason) = clear()

    private fun clear() {
        holes.clear()
        lastChunkX = Int.MIN_VALUE
        lastChunkZ = Int.MIN_VALUE
        ticksSinceScan = 0
    }

    private fun maybeRescan() {
        val player = mc.player ?: return

        val cx = player.chunkPosition().x
        val cz = player.chunkPosition().z
        ticksSinceScan++

        val moved = cx != lastChunkX || cz != lastChunkZ
        if (!moved && ticksSinceScan < RESCAN_TICKS) return

        lastChunkX = cx
        lastChunkZ = cz
        ticksSinceScan = 0

        rescan()
    }

    private fun rescan() {
        val world = mc.level ?: return
        val player = mc.player ?: return

        holes.clear()

        val radius = ((range.value shr 4) + 1).coerceAtMost(MAX_CHUNK_RADIUS)
        val centerX = player.chunkPosition().x
        val centerZ = player.chunkPosition().z

        val bottom = world.minY
        val band = depth.value

        for (cx in centerX - radius..centerX + radius) {
            for (cz in centerZ - radius..centerZ + radius) {
                val chunk = world.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) ?: continue

                val baseX = cx shl 4
                val baseZ = cz shl 4

                for (ox in 0 until 16) {
                    for (oz in 0 until 16) {
                        val x = baseX + ox
                        val z = baseZ + oz

                        // The cheap rejection: almost every column has bedrock down here.
                        if (!chunk.getBlockState(BlockPos(x, bottom, z)).isAir) continue

                        var clear = true
                        for (dy in 1 until band) {
                            if (chunk.getBlockState(BlockPos(x, bottom + dy, z)).isAir) continue
                            clear = false
                            break
                        }
                        if (!clear) continue

                        holes.add(BlockPos.asLong(x, bottom + band - 1, z))
                    }
                }
            }
        }
    }

    private companion object {
        const val RESCAN_TICKS = 40
        const val MAX_CHUNK_RADIUS = 8
    }
}
