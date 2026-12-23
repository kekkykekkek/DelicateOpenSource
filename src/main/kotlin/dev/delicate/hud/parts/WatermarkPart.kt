package dev.delicate.hud.parts

import dev.delicate.DelicateMod
import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** The client name, with its version riding along in a dimmed tone. */
class WatermarkPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "watermark",
        displayName = "Watermark",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 4,
        offsetY = 4,
    ) {
    // Unprefixed: this key predates the split into parts.
    private val colour = color("Watermark Color", default = ModColor(170, 170, 255, 255), prefix = false)
    private val showVersion = bool("Version", "Show the version beside the name", true)

    private var nameW = 0
    private var versionW = 0

    override fun measure(tr: Font) {
        nameW = tr.fontWidth(DelicateMod.NAME)
        versionW = if (showVersion.value) tr.fontWidth(DelicateMod.VERSION) + LABEL_GAP else 0

        element.w = nameW + versionW + PAD * 2
        element.h = tr.lineHeight + PAD * 2
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        panel(context, theme)

        val textY = element.y + PAD
        val accent = colour.value.argb
        context.drawFontShadow(tr, DelicateMod.NAME, element.x + PAD, textY, accent)

        if (!showVersion.value) return
        context.drawFontShadow(
            tr,
            DelicateMod.VERSION,
            element.x + PAD + nameW + LABEL_GAP,
            textY,
            Render2D.scaleAlpha(Render2D.shade(accent, 0.75f), 0.8f),
        )
    }
}
