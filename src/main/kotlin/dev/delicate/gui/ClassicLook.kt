package dev.delicate.gui

import dev.delicate.config.GlobalSettings
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.drawFontShadowMono
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.font.monoWidth
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.module.Module
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.Binds
import dev.delicate.module.setting.ModColor
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** The ClickGUI's original look: its palette, read from the picked colours, and the column header, module row and field drawn in it. */
internal object ClassicLook {
    private fun argb(
        c: ModColor,
        alpha: Int = c.a,
    ): Int = (alpha shl 24) or (c.r shl 16) or (c.g shl 8) or c.b

    private fun darken(
        c: ModColor,
        factor: Float,
        alpha: Int = 255,
    ): Int {
        val r = (c.r * factor).toInt().coerceIn(0, 255)
        val g = (c.g * factor).toInt().coerceIn(0, 255)
        val b = (c.b * factor).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (r shl 16) or (g shl 8) or b
    }

    val CARD_BG get() = argb(GlobalSettings.backgroundColor, 0xE6)
    val CARD_BORDER get() = argb(GuiTheme.border, 0xB4)
    const val SHADOW = 0x70000000
    val SETTINGS_BG get() = darken(GlobalSettings.backgroundColor, 1.7f, 0xF2)
    private val ROW_HOVER get() = argb(GuiTheme.hover, 0x9A)
    private val ROW_ENABLED get() = argb(GuiTheme.enabled, 255)
    private val HEADER_TOP get() = argb(GuiTheme.header, 255)
    private val HEADER_BOT get() = darken(GuiTheme.header, 0.55f)
    private val HEADER_LINE get() = darken(GuiTheme.accent, 0.75f)
    val TEXT get() = argb(GlobalSettings.textColor, 255)
    val TEXT_OFF get() = darken(GlobalSettings.textColor, 0.55f)
    val TEXT_DIM get() = darken(GlobalSettings.textColor, 0.35f)
    private val SEARCH_BG get() = argb(GlobalSettings.backgroundColor, 0x66)
    private val SEARCH_BORDER get() = argb(GuiTheme.border, 255)
    val SEARCH_TEXT get() = darken(GlobalSettings.textColor, 0.8f)
    val BAR_TOP get() = darken(GlobalSettings.backgroundColor, 2.5f, 0xF2)
    val BAR_BOT get() = argb(GlobalSettings.backgroundColor, 0xF2)
    val TAB_TOP get() = argb(GuiTheme.accent, 255)
    val TAB_BOT get() = darken(GuiTheme.accent, 0.6f)
    val TAB_HOVER_TOP get() = argb(GuiTheme.hover, 255)
    val TAB_HOVER_BOT get() = darken(GuiTheme.hover, 0.55f)

    /** Title bar: the header colour fading down, an accent line under it, the name and how many modules it shows. */
    fun header(
        context: GuiGraphicsExtractor,
        tr: Font,
        panel: Panel,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        radius: Int,
        folded: Boolean,
        count: Int,
        hovered: Boolean,
        hover: Float,
        grabbable: Boolean,
    ) {
        val top = Render2D.lerpArgb(HEADER_TOP, 0xFFFFFFFF.toInt(), 0.06f * hover)
        Render2D.roundedGradient(context, x, y, x + w, y + h, radius, top, HEADER_BOT, if (folded) Render2D.CORNERS_ALL else Render2D.CORNERS_TOP)
        if (!folded) Render2D.rect(context, x + 1, y + h - 1, x + w - 1, y + h, HEADER_LINE)

        val textY = y + (h - tr.lineHeight) / 2
        val countText = "$count"
        val countX = x + w - 6 - tr.fontWidth(countText)
        val title = panel.category.displayName
        // In a narrow column the name matters more than the count, so the count gives way first.
        val showCount = tr.fontWidth(title) <= countX - 6 - (x + 7)
        context.drawFontShadow(tr, Widgets.fitHead(tr, title, (if (showCount) countX - 6 else x + w - 6) - (x + 7)), x + 7, textY, TEXT)
        if (showCount) context.drawFontShadow(tr, countText, countX, textY, Render2D.scaleAlpha(TEXT, 0.55f))
        if (hovered && grabbable) context.requestCursor(Cursors.MOVE)
    }

    /** Module row: filled while on, a softer fill under the cursor, + or - for its settings and its key. */
    fun moduleRow(
        context: GuiGraphicsExtractor,
        tr: Font,
        module: Module,
        x: Int,
        rowY: Int,
        w: Int,
        h: Int,
        hover: Float,
        on: Float,
        expanded: Boolean,
        hovered: Boolean,
        clickable: Boolean,
        bindClash: Boolean,
    ) {
        if (on > 0.002f) Render2D.rect(context, x, rowY, x + w, rowY + h, Render2D.scaleAlpha(ROW_ENABLED, on))
        if (hover > 0.002f) Render2D.rect(context, x, rowY, x + w, rowY + h, Render2D.scaleAlpha(ROW_HOVER, hover * (1f - 0.45f * on)))

        val ty = rowY + (h - tr.lineHeight) / 2
        val lit = maxOf(on, hover)
        var rightEdge = x + w - 6
        // Like the chevron in Modern: on the row under the cursor and on open ones, not down the whole column.
        val markShown = maxOf(hover, if (expanded) 1f else 0f)
        if (module.visibleSettings().isNotEmpty() && markShown > 0.01f) {
            val mark = if (expanded) "-" else "+"
            rightEdge -= tr.monoWidth(mark)
            context.drawFontShadowMono(tr, mark, rightEdge, ty, Render2D.scaleAlpha(Render2D.lerpArgb(TEXT_DIM, TEXT, lit), markShown))
            rightEdge -= 4
        }

        val bind = module.bind
        if (bind != null && bind.isBound && ClickGuiModule.instance?.showBinds?.value != false) {
            val keyText = Binds.label(bind.value)
            val keyW = tr.fontWidth(keyText)
            // Only when the name still fits beside it.
            if (tr.fontWidth(module.name) + 8 <= rightEdge - keyW - (x + 7)) {
                context.drawFontShadow(tr, keyText, rightEdge - keyW, ty, if (bindClash) Ui.warning else Render2D.lerpArgb(TEXT_DIM, TEXT_OFF, lit))
                rightEdge -= keyW + 4
            }
        }

        rightEdge = ModernLook.pluginBadge(context, tr, module, x + 7, rightEdge, rowY, h, Render2D.lerpArgb(TEXT_DIM, TEXT_OFF, lit))

        val tx = x + 7 + (3f * hover).toInt()
        context.drawFontShadow(tr, Widgets.fitHead(tr, module.name, rightEdge - tx - 2), tx, ty, Render2D.lerpArgb(TEXT_OFF, TEXT, lit))
        if (hovered && clickable) context.requestCursor(Cursors.HAND)
    }

    /** A pill: see-through fill, its border lighting up to the accent with [glow]. */
    fun field(
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        glow: Float,
    ) {
        val radius = h / 2
        Render2D.roundedShadow(context, x, y, x + w, y + h, radius, SHADOW)
        Render2D.roundedRect(context, x, y, x + w, y + h, radius, SEARCH_BG)
        Render2D.roundedOutline(context, x, y, x + w, y + h, radius, Render2D.lerpArgb(SEARCH_BORDER, Ui.accent, glow))
    }
}
