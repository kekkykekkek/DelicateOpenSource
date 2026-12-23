package com.example.sandboxed

import dev.delicate.plugin.api.ModuleCategory
import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.api.PluginContext
import dev.delicate.plugin.api.PluginModule

/**
 * A sandboxed plugin: checked before it runs, and limited to `dev.delicate.plugin.api` and the permissions its manifest
 * lists. Every class must sit in the manifest's "package"; a rejected jar is told exactly which call was refused.
 */
class ExamplePlugin : Plugin() {
    override fun onLoad(ctx: PluginContext) {
        val marker = Marker(ctx)
        ctx.modules.register(marker)
        ctx.storage.get("last")?.let { ctx.log.info("The marker was last at $it") }

        // Runs as `.example-sandboxed set <x> <y> <z>`.
        ctx.commands.register("set", "Moves the marker: set <x> <y> <z>") { args, out ->
            val coords = args.mapNotNull { it.toIntOrNull() }
            if (coords.size != 3) return@register out.error("Usage: set <x> <y> <z>")
            val (x, y, z) = coords
            marker.moveTo(x, y, z)
            ctx.storage.put("last", "$x $y $z")
            out.info("Marker at $x $y $z")
        }
    }
}

/** Draws a box around one block while it is on. */
class Marker(
    ctx: PluginContext,
) : PluginModule(ctx, "Example Marker", "Draws a box around one block", ModuleCategory.RENDER) {
    private val x = int("X", 0, -30_000_000, 30_000_000)
    private val y = int("Y", 64, -64, 320)
    private val z = int("Z", 0, -30_000_000, 30_000_000)
    private val color = color("Color", 0xFFFF3355.toInt())
    private val filled = bool("Filled", "Fill the box as well as outlining it", true)

    init {
        onRenderWorld { draw ->
            val bx = x.value.toDouble()
            val by = y.value.toDouble()
            val bz = z.value.toDouble()
            if (filled.value) draw.filledBox(bx, by, bz, bx + 1, by + 1, bz + 1, (color.value and 0xFFFFFF) or 0x40000000)
            draw.box(bx, by, bz, bx + 1, by + 1, bz + 1, color.value)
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
