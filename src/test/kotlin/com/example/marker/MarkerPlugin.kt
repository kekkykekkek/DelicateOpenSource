package com.example.marker

import dev.delicate.plugin.api.ModuleCategory
import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.api.PluginContext
import dev.delicate.plugin.api.PluginModule

class MarkerPlugin : Plugin() {
    override fun onLoad(ctx: PluginContext) {
        val marker = Marker(ctx)
        ctx.modules.register(marker)
        ctx.storage.get("last")?.let { ctx.log.info("last marker was $it") }

        ctx.commands.register("set", "Moves the marker: set <x> <y> <z>") { args, out ->
            val coords = args.mapNotNull { it.toIntOrNull() }
            if (coords.size != 3) {
                out.error("Usage: set <x> <y> <z>")
            } else {
                marker.moveTo(coords[0], coords[1], coords[2])
                ctx.storage.put("last", "${coords[0]} ${coords[1]} ${coords[2]}")
                out.info("Marker at ${coords[0]} ${coords[1]} ${coords[2]}")
            }
        }
    }
}

class Marker(
    ctx: PluginContext,
) : PluginModule(ctx, "Block Marker", "Draws a box around one block", ModuleCategory.RENDER) {
    private val x = int("X", 0, -1000, 1000)
    private val y = int("Y", 64, -64, 320)
    private val z = int("Z", 0, -1000, 1000)
    private val outline = color("Outline", 0xFFFF3355.toInt())
    private val fill = color("Fill", 0x40FF3355)
    private val filled = bool("Filled", "Fill the box as well as outlining it", true)

    init {
        onRenderWorld { draw ->
            val bx = x.value.toDouble()
            val by = y.value.toDouble()
            val bz = z.value.toDouble()
            if (filled.value) draw.filledBox(bx, by, bz, bx + 1, by + 1, bz + 1, fill.value)
            draw.box(bx, by, bz, bx + 1, by + 1, bz + 1, outline.value)
            draw.line(bx + 0.5, by + 1, bz + 0.5, bx + 0.5, by + 4, bz + 0.5, outline.value)
        }
    }

    override fun onTick() {
        info = "${x.value} ${y.value} ${z.value}"
    }

    fun moveTo(
        nx: Int,
        ny: Int,
        nz: Int,
    ) {
        x.value = nx
        y.value = ny
        z.value = nz
    }
}
