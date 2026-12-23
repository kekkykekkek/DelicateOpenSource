package dev.delicate.gui

import dev.delicate.config.GlobalSettings
import dev.delicate.gui.ClickGui.Companion.ANIM_RATE
import dev.delicate.gui.ClickGui.Companion.TAB_ANIM_RATE
import dev.delicate.gui.ClickGui.Companion.animate
import dev.delicate.gui.ClickGui.Companion.approach
import dev.delicate.gui.ColumnDrags.Edge
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.gui.settings.RowHost
import dev.delicate.gui.settings.SettingRows
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.ColorSetting
import dev.delicate.render.Render2D
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.abs
import kotlin.math.roundToInt

/** Draws the ClickGUI's columns: each card with its module rows, their open settings, the scrollbar and the resize grips. */
internal class ColumnPainter(
    private val layout: ColumnLayout,
    private val drags: ColumnDrags,
    private val search: SearchBar,
    private val host: RowHost,
    private val tooltip: GuiTooltip,
) {
    private val minecraft: Minecraft get() = Minecraft.getInstance()
    private val classic get() = layout.classic
    private val ROW_RADIUS = 2
    private val CARD_RADIUS get() = ClickGuiModule.instance?.rounding?.value ?: 4
    private val SCROLL_W = 3

    /** The colour setting under the cursor this frame, its open picker included, for Ctrl+C and Ctrl+V. */
    var hoveredColor: ColorSetting? = null

    fun drawModulesPage(
        context: GuiGraphicsExtractor,
        mx: Double,
        my: Double,
    ) {
        // A plugin loaded with the GUI open brings a column nobody has placed yet.
        if (ClickGui.panels.any { it.x == Int.MIN_VALUE }) layout.placeUnplaced()
        val dragged = drags.panelDrag?.panel ?: drags.resizeDrag?.panel
        // Only the panel drawn on top under the cursor shows hover, matching the hit-testing.
        val top = dragged ?: layout.hoveredPanel(mx, my, header = true)
        for (panel in ColumnLayout.stacked) {
            if (panel === dragged) continue
            val hoverX = if (panel === top) mx else -1.0
            val hoverY = if (panel === top) my else -1.0
            drawGliding(context, panel, layout.panelW(panel), hoverX, hoverY, snap = drags.layoutDrag != null)
        }
        dragged?.let { drawGliding(context, it, layout.panelW(it), mx, my, snap = true) }
    }

    /** Draws a column at its eased position. */
    private fun drawGliding(
        context: GuiGraphicsExtractor,
        panel: Panel,
        cw: Int,
        mx: Double,
        my: Double,
        snap: Boolean,
    ) {
        if (snap || panel.drawX.isNaN()) {
            panel.drawX = panel.x.toFloat()
            panel.drawY = panel.y.toFloat()
        } else {
            panel.drawX = glide(panel.drawX, panel.x)
            panel.drawY = glide(panel.drawY, panel.y)
        }
        val realX = panel.x
        val realY = panel.y
        panel.x = panel.drawX.roundToInt()
        panel.y = panel.drawY.roundToInt()
        drawColumn(context, panel, panel.x, panel.y, cw, mx, my)
        GuiTheme.flat()
        panel.x = realX
        panel.y = realY
    }

    private fun glide(
        current: Float,
        target: Int,
    ): Float {
        val next = approach(current, target.toFloat(), GLIDE_RATE)
        return if (abs(next - target) < 0.5f) target.toFloat() else next
    }

    private fun drawColumn(
        context: GuiGraphicsExtractor,
        panel: Panel,
        x: Int,
        startY: Int,
        w: Int,
        mx: Double,
        my: Double,
    ) {
        val tr = minecraft.font
        val filtered = panel.filteredModules(search.query)
        panel.openAnim = approach(panel.openAnim, if (panel.collapsed) 0f else 1f, EXPAND_RATE)
        if (abs(panel.openAnim - if (panel.collapsed) 0f else 1f) < 0.002f) panel.openAnim = if (panel.collapsed) 0f else 1f
        val folded = panel.openAnim <= 0f
        layout.clampPanelScroll(panel, filtered)
        val bodyTop = layout.panelBodyTop(startY)
        val bodyBottom = layout.panelBodyBottom(panel, filtered)
        val cardBottom = layout.panelCardBottom(panel, filtered)
        val radius = CARD_RADIUS.toFloat()
        val classic = classic

        // The outline goes on last, over the rows' edges.
        if (classic) {
            Render2D.roundedShadow(context, x, startY, x + w, cardBottom, CARD_RADIUS, ClassicLook.SHADOW)
            Render2D.roundedRect(context, x, startY, x + w, cardBottom, CARD_RADIUS, ClassicLook.CARD_BG)
        } else {
            Widgets.panel(context, x, startY, x + w, cardBottom, radius, outline = 0)
        }

        // A cascading GUI colour is read at each row's height, so it flows down the column.
        GuiTheme.row(startY)
        val headerHovered = mx >= x && mx < x + w && my >= startY && my < startY + layout.CAT_HEADER_H
        val headerHover = animate(headerHoverAnim, panel, if (headerHovered) 1f else 0f)
        if (classic) {
            ClassicLook.header(context, tr, panel, x, startY, w, layout.CAT_HEADER_H, CARD_RADIUS, folded, filtered.size, headerHovered, headerHover, drags.panelDrag == null)
        } else {
            ModernLook.header(context, tr, panel, x, startY, w, layout.CAT_HEADER_H, radius, folded, filtered.size, mx, headerHovered, headerHover, search.query.isNotEmpty(), drags.panelDrag == null)
        }

        if (bodyBottom <= bodyTop) {
            outlineColumn(context, x, startY, w, cardBottom)
            return
        }

        Render2D.pushScissor(context, x, bodyTop, x + w, bodyBottom)

        var contentY = 0
        filtered.forEach { module ->
            val rowY = bodyTop + contentY - panel.scrollOffset
            val hovered = mx >= x && mx < x + w && my >= rowY && my < rowY + layout.MODULE_H && my >= bodyTop && my < bodyBottom

            if (rowY < bodyBottom && rowY + layout.MODULE_H > bodyTop) {
                GuiTheme.row(rowY)
                val hover = animate(hoverAnim, module, if (hovered) 1f else 0f)
                val on = animate(enableAnim, module, if (module.enabled) 1f else 0f)
                val expanded = layout.openSettings(panel, module) != null
                val bind = module.bind
                val clash = bind != null && bind.isBound && ModuleManager.bindClashes(bind.value, bind).isNotEmpty()
                if (classic) {
                    ClassicLook.moduleRow(context, tr, module, x, rowY, w, layout.MODULE_H, hover, on, expanded, hovered, drags.panelDrag == null, clash)
                } else {
                    ModernLook.moduleRow(context, tr, module, x, rowY, w, layout.MODULE_H, hover, on, expanded, hovered, drags.panelDrag == null, clash)
                }
                if (hovered && module.description.isNotEmpty() && drags.panelDrag == null && host.dragging == null && drags.resizeDrag == null &&
                    ClickGuiModule.instance?.tooltips?.value != false
                ) {
                    tooltip.offer(module.name, module.description)
                }
            }

            contentY += layout.MODULE_H

            val opened = layout.openSettings(panel, module)
            val open = animate(expandAnim, module, if (opened != null) 1f else 0f, EXPAND_RATE)
            if (open > 0.002f) {
                val shown = opened ?: module.visibleSettings()
                val full = shown.sumOf { SettingRows.of(it).height(host) } + layout.SETTINGS_PAD * 2
                val visible = if (open >= 0.998f) full else (full * GlobalSettings.ease(open)).toInt()
                val blockTop = bodyTop + contentY - panel.scrollOffset
                val clipTop = maxOf(blockTop, bodyTop)
                val clipBottom = minOf(blockTop + visible, bodyBottom)
                val animating = visible < full
                if (visible < full && clipBottom <= clipTop) {
                    contentY += visible
                    return@forEach
                }
                if (animating) Render2D.pushScissor(context, x, clipTop, x + w, clipBottom)

                GuiTheme.row(blockTop)
                if (classic) {
                    // Classic: the settings sit on a lighter card inset from the column, with the accent down its left.
                    Render2D.roundedRect(context, x + 3, blockTop, x + w - 3, blockTop + full, ROW_RADIUS, ClassicLook.SETTINGS_BG)
                    Render2D.roundedRect(context, x + 3, blockTop, x + 5, blockTop + full, ROW_RADIUS, Ui.accent, Render2D.CORNERS_LEFT)
                } else {
                    // The open settings sit in a well cut into the column, with a rail of the accent down its side.
                    Render2D.fill(context, x.toFloat(), blockTop.toFloat(), (x + w).toFloat(), (blockTop + full).toFloat(), Ui.surfaceSunken)
                    val px = Render2D.pixel(context)
                    Render2D.fill(context, x.toFloat(), blockTop.toFloat(), (x + w).toFloat(), blockTop + px, Ui.separator)
                    Render2D.fill(context, x.toFloat(), blockTop + full - px, (x + w).toFloat(), (blockTop + full).toFloat(), Ui.separator)
                    Render2D.fillRounded(context, x + 3f, blockTop + 3f, x + 4.5f, blockTop + full - 3f, 0.75f, Ui.fade(Ui.accent, 0.75f))
                }

                var settingOffset = layout.SETTINGS_PAD
                shown.forEach { setting ->
                    val settingY = blockTop + settingOffset
                    val row = SettingRows.of(setting)
                    val rh = row.height(host)
                    if (settingY < bodyBottom && settingY + rh > bodyTop && settingOffset < visible) {
                        GuiTheme.row(settingY)
                        row.draw(host, context, x, settingY, w, mx, my)
                        val labelH = row.labelHeight(rh)
                        if (mx >= x && mx < x + w && my >= maxOf(settingY, bodyTop) && my < minOf(settingY + labelH, bodyBottom)) {
                            tooltip.hoveredSetting = setting
                        }
                        if (setting is ColorSetting && mx >= x && mx < x + w && my >= maxOf(settingY, bodyTop) && my < minOf(settingY + rh, bodyBottom)) {
                            hoveredColor = setting
                        }
                    }
                    settingOffset += rh
                }

                if (animating) Render2D.popScissor(context)
                contentY += visible
            }
        }

        Render2D.popScissor(context)

        GuiTheme.row(startY)
        val overColumn = mx >= x && mx < x + w && my >= startY && my < cardBottom
        val scrollShow = animate(scrollAnim, panel, if (overColumn || panel === drags.panelDrag?.panel) 1f else 0f, ANIM_RATE)
        drawScrollbar(context, panel, x, w, bodyTop, bodyBottom, layout.panelContentHeight(panel, filtered), scrollShow)
        drawResizeHandles(context, panel, x, startY, w, cardBottom, mx, my)
        outlineColumn(context, x, startY, w, cardBottom)
    }

    private fun outlineColumn(
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        bottom: Int,
    ) {
        if (classic) {
            Render2D.roundedOutline(context, x, y, x + w, bottom, CARD_RADIUS, ClassicLook.CARD_BORDER)
        } else {
            Render2D.strokeRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), bottom.toFloat(), CARD_RADIUS.toFloat(), Ui.outline)
        }
    }

    /** Thin scroll indicator, drawn only when the column actually overflows, and only while the cursor is over it. */
    private fun drawScrollbar(
        context: GuiGraphicsExtractor,
        panel: Panel,
        x: Int,
        w: Int,
        bodyTop: Int,
        bodyBottom: Int,
        contentHeight: Int,
        alpha: Float,
    ) {
        Widgets.scrollbar(
            context,
            x + w - SCROLL_W - 2f,
            bodyTop + 2f,
            bodyBottom - 2f,
            contentHeight.toFloat(),
            (bodyBottom - bodyTop).toFloat(),
            panel.scrollOffset.toFloat(),
            0.35f + 0.65f * alpha,
            SCROLL_W.toFloat(),
        )
    }

    /** The grips that show on a column's right and bottom edges under the cursor, and the cursor that goes with them. */
    private fun drawResizeHandles(
        context: GuiGraphicsExtractor,
        panel: Panel,
        x: Int,
        y: Int,
        w: Int,
        bottom: Int,
        mx: Double,
        my: Double,
    ) {
        val drag = drags.resizeDrag?.takeIf { it.panel === panel }
        val idle = drags.panelDrag == null && host.dragging == null && drags.layoutDrag == null && drags.resizeDrag == null
        val edge = drag?.edge ?: if (idle) layout.resizeEdge(panel, x, y, w, bottom, mx, my) else null
        val bottomOn = animate(resizeBottomAnim, panel, if (edge == Edge.BOTTOM || edge == Edge.CORNER) 1f else 0f, TAB_ANIM_RATE)
        val rightOn = animate(resizeRightAnim, panel, if (edge == Edge.RIGHT || edge == Edge.CORNER) 1f else 0f, TAB_ANIM_RATE)
        val color = if (drag != null) Ui.accent else Ui.textSecondary

        if (bottomOn > 0.01f) {
            val cx = x + w / 2f
            val half = 7f + 3f * bottomOn
            Render2D.fillRounded(context, cx - half, bottom - 1f, cx + half, bottom + 1f, 1f, Ui.fade(color, bottomOn))
        }
        if (rightOn > 0.01f) {
            val cy = (y + bottom) / 2f
            val half = 7f + 3f * rightOn
            Render2D.fillRounded(context, x + w - 1f, cy - half, x + w + 1f, cy + half, 1f, Ui.fade(color, rightOn))
        }
        // While the bottom is held, a line marks how tall the column may grow, which its modules may not fill.
        val limit = panel.height
        if (drag != null && drag.edge != Edge.RIGHT && limit != null && panel.y + limit > bottom + 1) {
            val ly = (y + limit).toFloat()
            Render2D.fill(context, x.toFloat(), ly, (x + w).toFloat(), ly + Render2D.pixel(context), Ui.fade(Ui.accent, 0.6f))
        }

        when (edge) {
            Edge.RIGHT -> context.requestCursor(Cursors.RESIZE_EW)
            Edge.BOTTOM -> context.requestCursor(Cursors.RESIZE_NS)
            Edge.CORNER -> context.requestCursor(Cursors.RESIZE_NWSE)
            null -> {}
        }
    }

    companion object {
        private val headerHoverAnim = mutableMapOf<Panel, Float>()
        private val scrollAnim = mutableMapOf<Panel, Float>()
        private val resizeBottomAnim = mutableMapOf<Panel, Float>()
        private val resizeRightAnim = mutableMapOf<Panel, Float>()
        private val hoverAnim = mutableMapOf<Module, Float>()
        private val enableAnim = mutableMapOf<Module, Float>()
        private val expandAnim = mutableMapOf<Module, Float>()

        /** Settings open in about a sixth of a second. */
        private const val EXPAND_RATE = 18f

        /** How quickly a column glides to a new place after an Arrange or a resize. */
        private const val GLIDE_RATE = 16f

        /** Module rows fade in from rest the next time the GUI opens. */
        fun forgetFades() {
            hoverAnim.clear()
            enableAnim.clear()
        }
    }
}
