package dev.delicate.gui

import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.abs

enum class GuiPage(
    val label: String,
) {
    MODULES("ClickGUI"),
    WINDOWS("Windows"),
    WAYPOINTS("Waypoints"),
    PLUGINS("Plugins"),
    HUD_EDITOR("Hud Editor"),
}

/** The ClickGUI's row of page tabs, with a highlight that slides to the open one. */
internal class TabBar {
    private var indicatorX = -1f
    private val hoverAnim = mutableMapOf<GuiPage, Float>()

    fun draw(
        context: GuiGraphicsExtractor,
        tr: Font,
        bx: Int,
        by: Int,
        current: GuiPage,
        mouseX: Int,
        mouseY: Int,
        classic: Boolean,
    ) {
        val bw = WIDTH
        val bh = HEIGHT
        val barRadius = bh / 2f
        val tabRadius = TAB_H / 2f

        if (classic) {
            Render2D.roundedShadow(context, bx, by, bx + bw, by + bh, bh / 2, ClassicLook.SHADOW)
            Render2D.roundedGradient(context, bx, by, bx + bw, by + bh, bh / 2, ClassicLook.BAR_TOP, ClassicLook.BAR_BOT)
            Render2D.roundedOutline(context, bx, by, bx + bw, by + bh, bh / 2, ClassicLook.CARD_BORDER)
        } else {
            Widgets.panel(context, bx, by, bx + bw, by + bh, barRadius)
        }

        val activeX = (bx + PAD + current.ordinal * (TAB_W + GAP)).toFloat()
        indicatorX = if (indicatorX < 0f) activeX else ClickGui.approach(indicatorX, activeX, ClickGui.TAB_ANIM_RATE)
        val ity = (by + PAD).toFloat()
        val itx = indicatorX
        if (classic) {
            Render2D.roundedGradient(context, itx.toInt(), ity.toInt(), itx.toInt() + TAB_W, ity.toInt() + TAB_H, TAB_H / 2, ClassicLook.TAB_TOP, ClassicLook.TAB_BOT)
        } else {
            Render2D.softShadow(context, itx, ity + 1f, itx + TAB_W, ity + TAB_H + 1f, tabRadius, 4f, Ui.alpha(Ui.accent, 0x50))
            Render2D.fillRounded(context, itx, ity, itx + TAB_W, ity + TAB_H, tabRadius, Ui.accentHover, Ui.accent)
        }

        val icons = ClickGuiModule.instance?.showIcons != false
        GuiPage.entries.forEachIndexed { i, page ->
            val tx = bx + PAD + i * (TAB_W + GAP)
            val ty = by + PAD
            val active = page == current
            val hovered = mouseX >= tx && mouseX < tx + TAB_W && mouseY >= ty && mouseY < ty + TAB_H

            val glow = ClickGui.animate(hoverAnim, page, if (hovered && !active) 1f else 0f)
            if (glow > 0.002f) {
                if (classic) {
                    Render2D.roundedGradient(context, tx, ty, tx + TAB_W, ty + TAB_H, TAB_H / 2, Render2D.scaleAlpha(ClassicLook.TAB_HOVER_TOP, glow), Render2D.scaleAlpha(ClassicLook.TAB_HOVER_BOT, glow))
                } else {
                    Render2D.fillRounded(context, tx.toFloat(), ty.toFloat(), (tx + TAB_W).toFloat(), (ty + TAB_H).toFloat(), tabRadius, Ui.fade(Ui.hoverOverlay, glow))
                }
            }
            // How far the sliding highlight covers this tab, so its text turns as the highlight arrives.
            val covered = (1f - abs(indicatorX - tx) / TAB_W).coerceIn(0f, 1f)
            val ink =
                if (classic) {
                    Render2D.lerpArgb(Render2D.lerpArgb(ClassicLook.TEXT_OFF, ClassicLook.TEXT, glow), ClassicLook.TEXT, covered)
                } else {
                    Ui.mix(Ui.mix(Ui.textSecondary, Ui.textPrimary, glow), Ui.onAccent, covered)
                }

            val lbl = page.label
            val icon = icon(page)
            val contentW = tr.fontWidth(lbl) + if (icons) Icons.SIZE + 4 else 0
            var cx = tx + (TAB_W - contentW) / 2
            if (icons) {
                Icons.draw(context, tr, icon, cx, ty + (TAB_H - Icons.SIZE) / 2, ink)
                cx += Icons.SIZE + 4
            }
            context.drawFontShadow(tr, lbl, cx, ty + (TAB_H - tr.lineHeight) / 2, ink)
            if (hovered && !active) context.requestCursor(Cursors.HAND)
        }
    }

    /** The tab under ([mx], [my]) on a bar at ([bx], [by]), if any. */
    fun pageAt(
        bx: Int,
        by: Int,
        mx: Double,
        my: Double,
    ): GuiPage? {
        if (my < by || my >= by + HEIGHT) return null
        val ty = by + PAD
        return GuiPage.entries.withIndex().firstOrNull { (i, _) ->
            val tx = bx + PAD + i * (TAB_W + GAP)
            mx >= tx && mx < tx + TAB_W && my >= ty && my < ty + TAB_H
        }?.value
    }

    fun forgetHover() = hoverAnim.clear()

    private fun icon(page: GuiPage): Char = when (page) {
        GuiPage.MODULES -> Icons.TAB_MODULES
        GuiPage.WINDOWS -> Icons.TAB_WINDOWS
        GuiPage.WAYPOINTS -> Icons.TAB_WAYPOINTS
        GuiPage.PLUGINS -> Icons.LAYERS
        GuiPage.HUD_EDITOR -> Icons.TAB_HUD
    }

    companion object {
        private const val TAB_W = 88
        private const val TAB_H = 18
        private const val PAD = 3
        private const val GAP = 2

        val WIDTH = GuiPage.entries.size * TAB_W + (GuiPage.entries.size - 1) * GAP + PAD * 2
        const val HEIGHT = TAB_H + PAD * 2
    }
}
