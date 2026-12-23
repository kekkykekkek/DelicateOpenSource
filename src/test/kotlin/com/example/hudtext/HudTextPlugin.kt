package com.example.hudtext

import dev.delicate.plugin.api.HudDraw
import dev.delicate.plugin.api.ModuleCategory
import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.api.PluginContext
import dev.delicate.plugin.api.PluginHudPart
import dev.delicate.plugin.api.PluginModule

class HudTextPlugin : Plugin() {
    override fun onLoad(ctx: PluginContext) {
        ctx.modules.register(HelloHud(ctx))
    }
}

class HelloHud(
    ctx: PluginContext,
) : PluginModule(ctx, "Hello HUD", "A HUD element drawn by a plugin", ModuleCategory.CLIENT) {
    val message = text("Text", "Hello from a plugin")
    val textColor = color("Text Color", 0xFFFFFFFF.toInt())
    val background = color("Background", 0x90101018.toInt())
    val style = choice("Style", listOf("Box", "Plain"), "Box")
    var ticks = 0

    init {
        Banner(this)
    }

    override fun onEnable() {
        ticks = 0
    }

    override fun onTick() {
        ticks++
    }
}

class Banner(
    private val hud: HelloHud,
) : PluginHudPart(hud, "banner", "Hello Banner") {
    override fun render(draw: HudDraw) {
        val line = "${hud.message.value} (${hud.ticks / 20}s)"
        width = draw.textWidth(line) + 8
        height = draw.lineHeight + 6
        if (hud.style.value == "Box") draw.roundedRect(0f, 0f, width.toFloat(), height.toFloat(), 3f, hud.background.value)
        draw.text(line, 4f, 3f, hud.textColor.value)
    }
}
