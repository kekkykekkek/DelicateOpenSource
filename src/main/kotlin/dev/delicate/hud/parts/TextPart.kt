package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.hud.Placeholders
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** Lines of your own text, with live placeholders such as {fps} or {totems}. */
class TextPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "text",
        displayName = "Text",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 4,
        offsetY = 60,
        defaultOn = false,
    ) {
    private val lines =
        (1..LINES).map { n ->
            text("Line $n", "Your text. Placeholders: ${Placeholders.names}", if (n == 1) "{name} on {server}" else "", MAX_LENGTH)
        }
    private val color = color("Color", default = ModColor(255, 255, 255, 255))
    private val background = bool("Background", "Draw the HUD panel behind the text", true)

    private val rendered = ArrayList<String>(LINES)

    override fun measure(tr: Font) {
        rendered.clear()
        for (line in lines) {
            if (line.value.isNotBlank()) rendered.add(Placeholders.expand(line.value))
        }
        if (rendered.isEmpty()) return
        element.w = rendered.maxOf { tr.fontWidth(it) } + PAD * 2
        element.h = rendered.size * lineHeight(tr) - LINE_GAP + PAD * 2
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        if (rendered.isEmpty()) return
        if (background.value) panel(context, theme)
        val el = element
        for ((i, line) in rendered.withIndex()) {
            val x = if (rightAligned) el.x + el.w - PAD - tr.fontWidth(line) else el.x + PAD
            context.drawFontShadow(tr, line, x, el.y + PAD + i * lineHeight(tr), color.value.argb)
        }
    }

    private companion object {
        const val LINES = 4
        const val MAX_LENGTH = 96
    }
}
