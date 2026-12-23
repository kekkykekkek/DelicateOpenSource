package dev.delicate.plugin.impl

import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.plugin.api.HudDraw
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

class HudDrawImpl(
    private val context: GuiGraphicsExtractor,
    private val font: Font,
    override val width: Int,
    override val height: Int,
) : ScopedHandle(),
    HudDraw {
    override val lineHeight: Int get() = font.lineHeight

    override fun textWidth(text: String): Int {
        ensureOpen()
        return font.fontWidth(text.take(MAX_TEXT))
    }

    override fun text(
        text: String,
        x: Float,
        y: Float,
        color: Int,
    ) {
        if (use()) context.drawFontShadow(font, text.take(MAX_TEXT), x.toInt(), y.toInt(), color)
    }

    override fun rect(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        color: Int,
    ) {
        if (use()) Render2D.rect(context, x1.toInt(), y1.toInt(), x2.toInt(), y2.toInt(), color)
    }

    override fun roundedRect(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float,
        color: Int,
    ) {
        if (use() && x2 > x1 && y2 > y1) Render2D.fillRounded(context, x1, y1, x2, y2, radius.coerceIn(0f, 64f), color)
    }

    override fun outline(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float,
        color: Int,
    ) {
        if (use() && x2 > x1 && y2 > y1) Render2D.strokeRounded(context, x1, y1, x2, y2, radius.coerceIn(0f, 64f), color)
    }

    override fun circle(
        cx: Float,
        cy: Float,
        radius: Float,
        color: Int,
    ) {
        if (use() && radius > 0f) Render2D.circle(context, cx.toInt(), cy.toInt(), (radius * 2).toInt().coerceAtMost(2048), color)
    }
}
