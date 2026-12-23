package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.roundToInt

/** Your own player model, drawn the way the inventory screen draws it. */
class PlayerViewPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "playerview",
        displayName = "Player View",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 2,
        offsetY = 90,
        defaultOn = false,
    ) {
    private val scale = float("Scale", "Size of the model", 1f, 0.5f, 2f)
    private val background = bool("Background", "Draw the panel behind the model", false)

    override fun measure(tr: Font) {
        element.w = (BASE_W * scale.value).roundToInt()
        element.h = (BASE_H * scale.value).roundToInt()
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        val player = mc.player ?: return
        if (background.value) panel(context, theme)
        val x1 = element.x
        val y1 = element.y
        val x2 = x1 + element.w
        val y2 = y1 + element.h
        val size = (element.h * 0.42f).roundToInt().coerceAtLeast(1)
        // A point level with the chest, just in front: the model looks straight out.
        val lookX = (x1 + x2) / 2f
        val lookY = y1 + element.h * 0.3f
        Render2D.model(context, x1, y1, x2, y2, size, lookX, lookY, player)
    }

    private companion object {
        const val BASE_W = 40
        const val BASE_H = 64
    }
}
