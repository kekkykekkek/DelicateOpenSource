package dev.delicate.module.modules.render

import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.DrawScope
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import kotlin.math.floor

/** Draws chunk and region-file boundaries around you. */
class Borders :
    Module(
        name = "Borders",
        description = "Shows chunk and region-file boundaries",
        category = Category.RENDER,
    ) {
    private val chunks = bool("Chunks", "Outline the chunk you stand in", true)
    private val chunkGrid = int("Chunk Grid", "Chunks around you to mark on the ground", 2, 0, 8).visibleWhen { chunks.value }
    private val regions = bool("Regions", "Mark region-file boundaries, every 512 blocks", true)
    private val regionRange = int("Region Range", "How far to look for a region boundary", 256, 32, 1024).visibleWhen { regions.value }
    private val height = int("Height", "How far above and below your feet to draw", 8, 1, 64)
    private val width = float("Width", "Line width", 1.5f, 0.5f, 4f)
    private val chunkColor = color("Chunk Color", default = ModColor(255, 220, 90, 200)).visibleWhen { chunks.value }
    private val regionColor = color("Region Color", default = ModColor(255, 80, 80, 230)).visibleWhen { regions.value }

    override fun onEnable() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            val player = mc.player ?: return@onEvent
            val px = player.x
            val pz = player.z
            val feet = floor(player.y)
            val y0 = feet - height.value
            val y1 = feet + height.value
            val w = width.value

            event.ctx.draw {
                if (chunks.value) {
                    val x0 = Math.floorDiv(floor(px).toInt(), 16) * 16.0
                    val z0 = Math.floorDiv(floor(pz).toInt(), 16) * 16.0
                    val x1 = x0 + 16
                    val z1 = z0 + 16
                    val c = chunkColor.value
                    // The walls of this chunk, a post every four blocks.
                    var i = 0.0
                    while (i <= 16) {
                        line(x0 + i, y0, z0, x0 + i, y1, z0, c, w)
                        line(x0 + i, y0, z1, x0 + i, y1, z1, c, w)
                        line(x0, y0, z0 + i, x0, y1, z0 + i, c, w)
                        line(x1, y0, z0 + i, x1, y1, z0 + i, c, w)
                        i += 4
                    }
                    var y = y0
                    while (y <= y1) {
                        line(x0, y, z0, x1, y, z0, c, w)
                        line(x0, y, z1, x1, y, z1, c, w)
                        line(x0, y, z0, x0, y, z1, c, w)
                        line(x1, y, z0, x1, y, z1, c, w)
                        y += 4
                    }
                    // The neighbours as a grid at foot level.
                    val n = chunkGrid.value
                    if (n > 0) {
                        val gx0 = x0 - n * 16
                        val gx1 = x1 + n * 16
                        val gz0 = z0 - n * 16
                        val gz1 = z1 + n * 16
                        for (k in -n..(n + 1)) {
                            span(x0 + k * 16, feet, gz0, gz1, alongZ = true, c, w * 0.75f)
                            span(z0 + k * 16, feet, gx0, gx1, alongZ = false, c, w * 0.75f)
                        }
                    }
                }

                if (regions.value) {
                    val r = regionRange.value
                    val c = regionColor.value
                    for (x in regionLines(px, r)) fence(x.toDouble(), pz - r, pz + r, y0, y1, alongZ = true, c = c, w = w * 1.5f)
                    for (z in regionLines(pz, r)) fence(z.toDouble(), px - r, px + r, y0, y1, alongZ = false, c = c, w = w * 1.5f)
                }
            }
        }
    }

    /** Every multiple of 512 within [range] of [at]. */
    private fun regionLines(
        at: Double,
        range: Int,
    ): List<Int> {
        val first = Math.floorDiv(floor(at - range).toInt(), REGION) + 1
        val last = Math.floorDiv(floor(at + range).toInt(), REGION)
        return (first..last).map { it * REGION }
    }

    /** A wall of lines on a region boundary: top, bottom, and a post every 16 blocks. */
    private fun DrawScope.fence(
        at: Double,
        from: Double,
        to: Double,
        y0: Double,
        y1: Double,
        alongZ: Boolean,
        c: ModColor,
        w: Float,
    ) {
        span(at, y0, from, to, alongZ, c, w)
        span(at, y1, from, to, alongZ, c, w)
        var s = floor(from / 16) * 16
        while (s <= to) {
            if (alongZ) line(at, y0, s, at, y1, s, c, w) else line(s, y0, at, s, y1, at, c, w)
            s += 16
        }
    }

    /** A long level line in 16-block pieces: fog is per vertex, so one piece reaching far both ways is fogged end to end. */
    private fun DrawScope.span(
        at: Double,
        y: Double,
        from: Double,
        to: Double,
        alongZ: Boolean,
        c: ModColor,
        w: Float,
    ) {
        var a = from
        while (a < to) {
            val b = minOf(a + 16, to)
            if (alongZ) line(at, y, a, at, y, b, c, w) else line(a, y, at, b, y, at, c, w)
            a = b
        }
    }

    private companion object {
        const val REGION = 512
    }
}
