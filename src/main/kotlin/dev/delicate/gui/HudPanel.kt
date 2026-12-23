package dev.delicate.gui

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.config.ConfigManager
import dev.delicate.config.GlobalSettings
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** The HUD editor's element list: every element with an eye to show or hide it, and the snap, grid, reset and fold controls. */
internal object HudPanel {
    /** Reset takes two clicks; the first arms it until this time. */
    private var resetArmedUntil = 0L

    // Where the panel is, in the ClickGUI's own units.
    private var panelX = Int.MIN_VALUE
    private var panelY = Int.MIN_VALUE
    private var panelFolded = false
    private var panelDrag: IntArray? = null
    private var panelScroll = 0
    private val panelZones = ArrayList<Pair<String, IntArray>>()
    private var panelBox = IntArray(4)

    fun endDrag() {
        panelDrag = null
    }

    /** Draws the element list in the ClickGUI's units: [vw] by [vh], the panel's own scale. */
    fun render(
        context: GuiGraphicsExtractor,
        tr: Font,
        vw: Int,
        vh: Int,
        mx: Int,
        my: Int,
    ) {
        panelZones.clear()
        val w = PANEL_W
        val listMax = ((vh * 0.6f).toInt() - PANEL_HEADER - PANEL_FOOTER).coerceAtLeast(PANEL_ROW * 3)
        val listH = if (panelFolded) 0 else minOf(HudEditor.all.size * PANEL_ROW + 4, listMax)
        val h = PANEL_HEADER + if (panelFolded) 0 else listH + PANEL_FOOTER
        if (panelX == Int.MIN_VALUE) {
            panelX = vw - w - 12
            panelY = (vh - h) / 2
        }
        panelX = panelX.coerceIn(2, (vw - w - 2).coerceAtLeast(2))
        panelY = panelY.coerceIn(2, (vh - h - 2).coerceAtLeast(2))
        val x = panelX
        val y = panelY
        panelBox = intArrayOf(x, y, w, h)

        Widgets.panel(context, x, y, x + w, y + h, Ui.radius.toFloat())

        // Title, then snap, grid, reset and fold.
        val titleY = y + (PANEL_HEADER - tr.lineHeight) / 2
        Icons.draw(context, tr, Icons.TAB_HUD, x + 7, y + (PANEL_HEADER - Icons.SIZE) / 2, Ui.accent)
        context.drawFontShadow(tr, "HUD", x + 7 + Icons.SIZE + 5, titleY, Ui.textPrimary)
        var bx = x + w - 4
        val size = PANEL_HEADER - 6
        for ((key, icon, on) in listOf(
            Triple("fold", if (panelFolded) Icons.CHEVRON_DOWN else Icons.CHEVRON_UP, false),
            Triple("reset", Icons.RESET, System.currentTimeMillis() < resetArmedUntil),
            Triple("grid", Icons.GRID, GlobalSettings.hudGrid),
            Triple("snap", Icons.MAGNET, GlobalSettings.hudSnap),
        )) {
            bx -= size
            val hot = mx >= bx && mx < bx + size && my >= y + 3 && my < y + 3 + size
            if (on) Render2D.fillRounded(context, bx.toFloat(), y + 3f, (bx + size).toFloat(), (y + 3 + size).toFloat(), Ui.controlRadius, if (key == "reset") Ui.alpha(Ui.danger, 0x40) else Ui.accentSoft)
            Widgets.iconButton(context, tr, bx, y + 3, size, icon, if (hot) 1f else 0f, if (on) (if (key == "reset") Ui.danger else Ui.accent) else Ui.textTertiary, if (key == "reset" && on) Ui.danger else Ui.textPrimary)
            panelZones.add(key to intArrayOf(bx, y + 3, size, size))
            if (hot) context.requestCursor(Cursors.HAND)
            bx -= 1
        }
        if (mx >= x && mx < bx && my >= y && my < y + PANEL_HEADER && panelDrag == null) context.requestCursor(Cursors.MOVE)
        if (panelFolded) return

        Widgets.separator(context, x, x + w, y + PANEL_HEADER - 1)
        val listTop = y + PANEL_HEADER + 2
        val visible = (listH - 4) / PANEL_ROW
        panelScroll = panelScroll.coerceIn(0, (HudEditor.all.size - visible).coerceAtLeast(0))
        Render2D.pushScissor(context, x, listTop, x + w, listTop + listH - 4)
        HudEditor.all.forEachIndexed { i, el ->
            val ry = listTop + (i - panelScroll) * PANEL_ROW
            if (ry + PANEL_ROW <= listTop || ry >= listTop + listH) return@forEachIndexed
            val on = el.isShown()
            val isSelected = HudEditor.isSelected(el)
            val rowHot = mx >= x && mx < x + w && my >= ry && my < ry + PANEL_ROW && my >= listTop && my < listTop + listH - 4
            val hover = Anim.bool("hudrow" to el.id, rowHot, Anim.FAST)
            if (isSelected) {
                Render2D.fillRounded(context, x + 3f, ry.toFloat(), x + w - 3f, (ry + PANEL_ROW).toFloat(), Ui.controlRadius, Ui.accentSoft)
            } else if (hover > 0.01f) {
                Render2D.fillRounded(context, x + 3f, ry.toFloat(), x + w - 3f, (ry + PANEL_ROW).toFloat(), Ui.controlRadius, Ui.fade(Ui.hoverOverlay, hover))
            }
            val eyeX = x + 6
            val eyeHot = rowHot && mx < eyeX + Icons.SIZE + 3
            Icons.draw(
                context,
                tr,
                if (on) Icons.EYE else Icons.EYE_OFF,
                eyeX,
                ry + (PANEL_ROW - Icons.SIZE) / 2,
                if (eyeHot) {
                    Ui.textPrimary
                } else if (on) {
                    Ui.accent
                } else {
                    Ui.textDisabled
                },
            )
            // A size other than 100% shows at the end of the row.
            val size = if (el.percent != 100) "${el.percent}%" else ""
            val sizeW = if (size.isEmpty()) 0 else tr.fontWidth(size) + 4
            if (size.isNotEmpty()) context.drawFontShadow(tr, size, x + w - 8 - sizeW + 4, ry + (PANEL_ROW - tr.lineHeight) / 2, Ui.textTertiary)
            context.drawFontShadow(tr, Widgets.fitHead(tr, el.displayName, w - 30 - sizeW), eyeX + Icons.SIZE + 5, ry + (PANEL_ROW - tr.lineHeight) / 2, if (on || isSelected) Ui.textPrimary else Ui.textTertiary)
            panelZones.add("eye:${el.id}" to intArrayOf(x, ry, Icons.SIZE + 9, PANEL_ROW))
            panelZones.add("row:${el.id}" to intArrayOf(x, ry, w, PANEL_ROW))
            if (rowHot) context.requestCursor(Cursors.HAND)
        }
        Render2D.popScissor(context)
        Widgets.scrollbar(context, x + w - 4f, listTop.toFloat(), (listTop + listH - 4).toFloat(), HudEditor.all.size.toFloat(), visible.toFloat(), panelScroll.toFloat(), 1f)

        val hint =
            if (System.currentTimeMillis() < resetArmedUntil) {
                "Click reset again to confirm"
            } else {
                HINTS.firstOrNull { tr.fontWidth(it) <= w - 12 } ?: HINTS.last()
            }
        val footY = y + h - PANEL_FOOTER
        Widgets.separator(context, x, x + w, footY)
        context.drawFontShadow(tr, Widgets.fitHead(tr, hint, w - 12), x + 6, footY + (PANEL_FOOTER - tr.lineHeight) / 2, if (System.currentTimeMillis() < resetArmedUntil) Ui.danger else Ui.textTertiary)
    }

    /** Whether the point, in the ClickGUI's units, is over the element list's panel. */
    fun contains(
        mx: Double,
        my: Double,
    ): Boolean {
        val b = panelBox
        return mx >= b[0] && mx < b[0] + b[2] && my >= b[1] && my < b[1] + b[3]
    }

    /** True when the press was on the element list's panel. In the ClickGUI's units. */
    fun clicked(
        mx: Double,
        my: Double,
        button: Int,
    ): Boolean {
        val b = panelBox
        if (!(mx >= b[0] && mx < b[0] + b[2] && my >= b[1] && my < b[1] + b[3])) return false
        HudEditor.closeMenu()
        val hit = panelZones.firstOrNull { (_, z) -> mx >= z[0] && mx < z[0] + z[2] && my >= z[1] && my < z[1] + z[3] }?.first
        when {
            hit == "snap" -> GlobalSettings.hudSnap = !GlobalSettings.hudSnap

            hit == "grid" -> GlobalSettings.hudGrid = !GlobalSettings.hudGrid

            hit == "fold" -> panelFolded = !panelFolded

            hit == "reset" -> {
                if (System.currentTimeMillis() < resetArmedUntil) {
                    resetArmedUntil = 0L
                    HudEditor.resetLayout()
                    ConfigManager.markDirty()
                } else {
                    resetArmedUntil = System.currentTimeMillis() + RESET_ARM_MS
                }
            }

            hit != null && hit.startsWith("eye:") -> {
                val el = HudEditor.element(hit.removePrefix("eye:"))
                el?.setShown?.invoke(!el.isShown())
                ConfigManager.markDirty()
            }

            hit != null && hit.startsWith("row:") -> {
                HudEditor.toggleSelected(HudEditor.element(hit.removePrefix("row:")))
            }

            // Anywhere else on the title bar drags the panel.
            my < b[1] + PANEL_HEADER && button == InputConstants.MOUSE_BUTTON_LEFT -> panelDrag = intArrayOf((mx - b[0]).toInt(), (my - b[1]).toInt())
        }
        if (hit == "snap" || hit == "grid") ConfigManager.markDirty()
        return true
    }

    fun dragged(
        mx: Double,
        my: Double,
    ): Boolean {
        val d = panelDrag ?: return false
        panelX = mx.toInt() - d[0]
        panelY = my.toInt() - d[1]
        return true
    }

    fun scrolled(
        mx: Double,
        my: Double,
        vertical: Double,
    ): Boolean {
        val b = panelBox
        if (!(mx >= b[0] && mx < b[0] + b[2] && my >= b[1] && my < b[1] + b[3])) return false
        panelScroll = (panelScroll - vertical.toInt()).coerceAtLeast(0)
        return true
    }

    private const val RESET_ARM_MS = 3000L

    private const val PANEL_W = 128

    /** The editor's keys, said as fully as the panel has room for. */
    private val HINTS =
        listOf(
            "Scroll: size  ·  Alt: no snap  ·  Arrows: nudge",
            "Scroll: size · Alt: no snap · Arrows: nudge",
            "Scroll: size  ·  Alt: no snap",
            "Scroll: size · Alt: no snap",
            "Scroll to resize",
        )

    private const val PANEL_HEADER = 18
    private const val PANEL_ROW = 14
    private const val PANEL_FOOTER = 15
}
