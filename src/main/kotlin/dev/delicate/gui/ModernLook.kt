package dev.delicate.gui

import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.gui.settings.RowKit
import dev.delicate.module.Module
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.Binds
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** The ClickGUI's flat look: a column's title bar and module rows, drawn from [Ui]'s palette. */
internal object ModernLook {
    /** The column's title bar: icon, name, how many modules it shows, and whether it is folded. */
    fun header(
        context: GuiGraphicsExtractor,
        tr: Font,
        panel: Panel,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        radius: Float,
        folded: Boolean,
        count: Int,
        mx: Double,
        hovered: Boolean,
        hover: Float,
        searching: Boolean,
        grabbable: Boolean,
    ) {
        val style = ClickGuiModule.instance
        val accentHeader = style?.accentHeaders != false
        val corners = if (folded) Render2D.CORNERS_ALL else Render2D.CORNERS_TOP

        val ink: Int
        val iconInk: Int
        val quiet: Int
        if (accentHeader) {
            val top = Ui.mix(Ui.header, 0xFFFFFFFF.toInt(), 0.06f * hover)
            Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), radius, top, Ui.mix(top, 0xFF000000.toInt(), 0.32f), corners)
            // A thin highlight along the top edge, the way light catches a cut face.
            Render2D.fillRounded(context, x + radius, y.toFloat(), x + w - radius, y + Render2D.pixel(context), 0f, 0x26FFFFFF)
            ink = if (Ui.luminance(Ui.header) > 0.62f) 0xFF14141C.toInt() else 0xFFFFFFFF.toInt()
            iconInk = ink
            quiet = Ui.fade(ink, 0.62f)
        } else {
            if (hover > 0.01f) Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), radius, Ui.fade(Ui.hoverOverlay, hover * 0.6f), corners)
            if (!folded) Widgets.separator(context, x, x + w, y + h - 1)
            ink = Ui.textPrimary
            iconInk = Ui.accent
            quiet = Ui.textTertiary
        }

        var tx = x + 7
        val textY = y + (h - tr.lineHeight) / 2
        if (style?.showIcons != false) {
            Icons.draw(context, tr, Icons.of(panel.category), tx, y + (h - Icons.SIZE) / 2, iconInk)
            tx += Icons.SIZE + 5
        }
        val chevronX = x + w - Icons.SIZE - 5
        val countText = "$count"
        val countW = tr.fontWidth(countText)
        val countX = chevronX - 4 - countW
        // In a narrow column the name matters more than the count, so the count gives way first.
        val title = panel.category.displayName
        val showCount = tr.fontWidth(title) <= countX - 6 - tx
        context.drawFontShadow(tr, Widgets.fitHead(tr, title, (if (showCount) countX - 6 else chevronX - 4) - tx), tx, textY, ink)
        if (showCount) context.drawFontShadow(tr, countText, countX, textY, if (searching && count > 0 && !accentHeader) Ui.accent else quiet)
        val onChevron = hovered && mx >= chevronX - 3
        Icons.draw(context, tr, if (panel.collapsed) Icons.CHEVRON_RIGHT else Icons.CHEVRON_DOWN, chevronX, y + (h - Icons.SIZE) / 2, if (onChevron) ink else Ui.mix(quiet, ink, hover * 0.5f))
        if (hovered && grabbable) context.requestCursor(if (onChevron) Cursors.HAND else Cursors.MOVE)
    }

    /** One module: its name, an accent bar while it is on, its bind, and a chevron when it has settings. */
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
        if (on > 0.002f) {
            Render2D.fillGradient(
                context,
                x.toFloat(),
                rowY.toFloat(),
                (x + w).toFloat(),
                (rowY + h).toFloat(),
                Ui.fade(Ui.enabledOverlay, on),
                Ui.fade(Ui.enabledOverlay, on * 0.35f),
                Ui.fade(Ui.enabledOverlay, on * 0.35f),
                Ui.fade(Ui.enabledOverlay, on),
            )
            val inset = 3f + (h / 2f - 3f) * (1f - on)
            Render2D.fillRounded(context, x + 2f, rowY + inset, x + 4f, rowY + h - inset, 1f, Ui.accent)
        }
        if (hover > 0.002f) {
            Render2D.fill(context, x.toFloat(), rowY.toFloat(), (x + w).toFloat(), (rowY + h).toFloat(), Ui.fade(Ui.hoverOverlay, hover))
        }

        val ty = rowY + (h - tr.lineHeight) / 2
        var rightEdge = x + w - 5
        // The chevron shows on the row under the cursor and on open ones; a whole column of them is only noise.
        if (module.visibleSettings().isNotEmpty()) {
            val chevron = if (expanded) Icons.CHEVRON_DOWN else Icons.CHEVRON_RIGHT
            val show = maxOf(hover, if (expanded) 1f else 0f)
            if (show > 0.01f) {
                rightEdge -= Icons.SIZE
                Icons.draw(context, tr, chevron, rightEdge, rowY + (h - Icons.SIZE) / 2, Ui.fade(Ui.mix(Ui.textTertiary, Ui.textPrimary, hover), show))
                rightEdge -= 3
            }
        }

        val nameRoom = rightEdge - (x + RowKit.TEXT_INSET)
        val bind = module.bind
        if (bind != null && bind.isBound && ClickGuiModule.instance?.showBinds != null && ClickGuiModule.instance?.showBinds?.value != false) {
            val keyText = Binds.label(bind.value)
            val chipW = Widgets.chipWidth(tr, keyText)
            // Only when the name still fits beside it.
            if (tr.fontWidth(module.name) + 6 + chipW <= nameRoom) {
                val chipH = tr.lineHeight + 2
                Widgets.chip(context, tr, rightEdge - chipW, rowY + (h - chipH) / 2, chipH, keyText, if (bindClash) Ui.warning else Ui.mix(Ui.textTertiary, Ui.textSecondary, maxOf(on, hover)))
                rightEdge -= chipW + 4
            }
        }

        rightEdge = pluginBadge(context, tr, module, x + RowKit.TEXT_INSET, rightEdge, rowY, h, Ui.mix(Ui.textTertiary, Ui.textSecondary, maxOf(on, hover)))

        val tx = x + RowKit.TEXT_INSET + (2f * hover).toInt()
        val textColor = Ui.mix(Ui.mix(Ui.textSecondary, Ui.textPrimary, hover), Ui.textPrimary, on)
        context.drawFontShadow(tr, Widgets.fitHead(tr, module.name, rightEdge - tx - 2), tx, ty, textColor)
        if (hovered && clickable) context.requestCursor(Cursors.HAND)
    }

    /** A plugin module's badge at the row's right, in both looks, when the name still fits; returns the new right edge. */
    fun pluginBadge(
        context: GuiGraphicsExtractor,
        tr: Font,
        module: Module,
        nameX: Int,
        rightEdge: Int,
        rowY: Int,
        h: Int,
        color: Int,
    ): Int {
        if (module.pluginOwner == null || tr.fontWidth(module.name) + Icons.SIZE + 6 > rightEdge - nameX) return rightEdge
        Icons.draw(context, tr, Icons.LAYERS, rightEdge - Icons.SIZE, rowY + (h - Icons.SIZE) / 2, color)
        return rightEdge - Icons.SIZE - 3
    }
}
