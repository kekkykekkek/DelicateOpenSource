package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.BoxStyle
import dev.delicate.render.GeometrySink
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.render.gpu.BoxMesh
import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.NaturalSpawner

/** Marks the blocks hostile mobs can spawn on. */
class LightOverlay :
    Module(
        name = "LightOverlay",
        description = "Marks where hostile mobs can spawn",
        category = Category.RENDER,
    ) {
    private val radius = int("Radius", "Blocks around you to check, sideways", 16, 4, 32)
    private val height = int("Height", "Blocks above and below you to check", 8, 2, 24)
    private val shape = enum("Shape", listOf("Cross", "Square"), 0, "How each spot is marked")
    private val night = bool("Night Spots", "Also mark spots under open sky, which only spawn at night", true)
    private val throughWalls = bool("Through Walls", "Draw over the world rather than behind it", false)
    private val alwaysColor = color("Always Color", "Dark even at noon", ModColor(255, 50, 50, 220))
    private val nightColor = color("Night Color", "Spawns once the sun is down", ModColor(255, 210, 40, 200))

    /** Found spots as packed positions, with the always ones first; [alwaysCount] splits them. */
    private val spots = LongArrayList()
    private var alwaysCount = 0
    private var ticks = 0

    private val mesh = BoxMesh("LightOverlay")
    private var dirty = true
    private var builtStyle = 0

    override fun onEnable() {
        ticks = SCAN_INTERVAL

        onEvent<TickEvent> {
            if (++ticks < SCAN_INTERVAL) return@onEvent
            ticks = 0
            scan()
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || spots.isEmpty) return@onEvent
            if (!BoxMesh.available) {
                event.ctx.draw(depth = !throughWalls.value) { drawSpots(this) }
                return@onEvent
            }
            // The marks only change with a scan or a setting: kept on the GPU, rebuilt when either does.
            val style = styleSignature()
            if (dirty || style != builtStyle) {
                dirty = false
                builtStyle = style
                val origin = mc.player?.blockPosition() ?: return@onEvent
                mesh.rebuild(origin.x, origin.y, origin.z) { drawSpots(this) }
            }
            mesh.queue(0.0, breathe = false, depthTested = !throughWalls.value)
        }
    }

    private fun drawSpots(sink: GeometrySink) {
        val width = BoxStyle.lineWidth()
        val always = alwaysColor.value
        val dusk = nightColor.value
        for (i in 0 until spots.size) {
            val packed = spots.getLong(i)
            val x = BlockPos.getX(packed).toDouble()
            val y = BlockPos.getY(packed) + 0.02
            val z = BlockPos.getZ(packed).toDouble()
            val color = if (i < alwaysCount) always else dusk
            val a = 0.2
            val b = 0.8
            if (shape.value == 0) {
                sink.line(x + a, y, z + a, x + b, y, z + b, color, width)
                sink.line(x + b, y, z + a, x + a, y, z + b, color, width)
            } else {
                sink.line(x + a, y, z + a, x + b, y, z + a, color, width)
                sink.line(x + b, y, z + a, x + b, y, z + b, color, width)
                sink.line(x + b, y, z + b, x + a, y, z + b, color, width)
                sink.line(x + a, y, z + b, x + a, y, z + a, color, width)
            }
        }
    }

    private fun styleSignature(): Int = ((alwaysColor.value.argb * 31 + nightColor.value.argb) * 31 + shape.value) * 31 + BoxStyle.lineWidth().toBits()

    override fun onDisable() = clear()

    override fun onReset(reason: ResetReason) = clear()

    private fun clear() {
        spots.clear()
        alwaysCount = 0
        mesh.close()
        dirty = true
    }

    private fun scan() {
        val level = mc.level ?: return clear()
        val player = mc.player ?: return clear()
        val limit = level.dimensionType().monsterSpawnBlockLightLimit()
        // A limit of 15 means block light never stops a spawn, as in the Nether.
        val lightMatters = limit < 15

        val always = LongArrayList()
        val atNight = LongArrayList()
        val origin = player.blockPosition()
        val r = radius.value
        val h = height.value
        val pos = BlockPos.MutableBlockPos()
        val below = BlockPos.MutableBlockPos()
        val above = BlockPos.MutableBlockPos()

        for (dx in -r..r) {
            for (dz in -r..r) {
                for (dy in -h..h) {
                    pos.set(origin.x + dx, origin.y + dy, origin.z + dz)
                    below.set(pos.x, pos.y - 1, pos.z)
                    above.set(pos.x, pos.y + 1, pos.z)

                    val state = level.getBlockState(pos)
                    if (!NaturalSpawner.isValidEmptySpawnBlock(level, pos, state, state.fluidState, EntityTypes.ZOMBIE)) continue
                    val headState = level.getBlockState(above)
                    if (!NaturalSpawner.isValidEmptySpawnBlock(level, above, headState, headState.fluidState, EntityTypes.ZOMBIE)) continue
                    if (!level.getBlockState(below).isValidSpawn(level, below, EntityTypes.ZOMBIE)) continue
                    if (lightMatters && level.getBrightness(LightLayer.BLOCK, pos) > limit) continue

                    if (level.getBrightness(LightLayer.SKY, pos) == 0) {
                        always.add(pos.asLong())
                    } else if (night.value) {
                        atNight.add(pos.asLong())
                    }
                }
            }
        }

        if (alwaysCount == always.size && spots.size == always.size + atNight.size && spots.subList(0, always.size) == always) {
            if (spots.subList(always.size, spots.size) == atNight) return
        }
        spots.clear()
        spots.addAll(always)
        spots.addAll(atNight)
        alwaysCount = always.size
        dirty = true
    }

    private companion object {
        const val SCAN_INTERVAL = 10
    }
}
