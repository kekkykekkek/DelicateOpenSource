package com.example.nearby

import dev.delicate.plugin.api.HudDraw
import dev.delicate.plugin.api.ModuleCategory
import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.api.PluginContext
import dev.delicate.plugin.api.PluginHudPart
import dev.delicate.plugin.api.PluginModule

class NearbyPlugin : Plugin() {
    override fun onLoad(ctx: PluginContext) {
        ctx.modules.register(Nearby(ctx))
    }
}

class Nearby(
    private val ctx: PluginContext,
) : PluginModule(ctx, "Nearby Players", "Lists the closest players", ModuleCategory.RENDER) {
    val count = int("Count", 5, 1, 10)
    var lines: List<String> = emptyList()

    init {
        NearbyPart(this)
    }

    override fun onTick() {
        val players = ctx.world.entities(128.0).filter { it.isPlayer }.take(count.value)
        lines = players.map { "${it.name} ${it.distance.toInt()}m ${if (it.isFriend) "(friend)" else ""}" }
        info = "${players.size}"
    }
}

class NearbyPart(
    private val module: Nearby,
) : PluginHudPart(module, "list", "Nearby List") {
    override fun render(draw: HudDraw) {
        val shown = if (module.lines.isEmpty()) listOf("Nobody nearby") else module.lines
        width = (shown.maxOfOrNull { draw.textWidth(it) } ?: 40) + 8
        height = shown.size * (draw.lineHeight + 2) + 4
        draw.roundedRect(0f, 0f, width.toFloat(), height.toFloat(), 3f, 0x90101018.toInt())
        var y = 3f
        for (line in shown) {
            draw.text(line, 4f, y, 0xFFFFFFFF.toInt())
            y += draw.lineHeight + 2
        }
    }
}
