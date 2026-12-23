package dev.delicate.gui.windows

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

object WindowStyle {
    const val PAGE_MARGIN = 10
    const val PAGE_GAP = 6

    /** Widest the lone panel on the Waypoints tab gets before it is centred instead. */
    const val WAYPOINTS_MAX_W = 480

    /** Space between a window's edge and its content. */
    const val PAD = 8

    const val ROW_H = 18
    const val SECTION_H = 16
    const val BTN_H = 16

    /** Shortest the Config window gets: its toolbar, the new-config row, one list row and the footer. */
    const val CONFIG_MIN_H = 144

    /** Shortest the Friends window gets: its buttons and status, and one row in each of its two lists. */
    const val FRIENDS_MIN_H = 138

    /** Height the Windows tab needs for its left column, the Config window above the Friends one. */
    const val WINDOWS_MIN_H = CONFIG_MIN_H + PAGE_GAP + FRIENDS_MIN_H
}

/** Rectangles drawn this frame, by name, so a click can be matched against what was on screen. */
class HitZones {
    private val zones = LinkedHashMap<String, IntArray>()

    fun clear() = zones.clear()

    fun add(
        name: String,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
    ) {
        zones[name] = intArrayOf(x, y, w, h)
    }

    operator fun get(name: String): IntArray? = zones[name]

    fun hit(
        name: String,
        mx: Double,
        my: Double,
    ): Boolean = zones[name]?.let { inside(it, mx, my) } == true

    /** The last-drawn zone under the point, which is the one on top. */
    fun at(
        mx: Double,
        my: Double,
    ): String? = zones.entries.lastOrNull { inside(it.value, mx, my) }?.key

    companion object {
        fun inside(
            z: IntArray,
            mx: Double,
            my: Double,
        ) = mx >= z[0] && mx < z[0] + z[2] && my >= z[1] && my < z[1] + z[3]
    }
}

/** Pieces the windows build their content from, on top of [Widgets]. */
object WindowKit {
    /**
     * A button that records its zone as [name] and animates its hover, scoped to the window by [key]. Returns its
     * width.
     */
    fun button(
        context: GuiGraphicsExtractor,
        tr: Font,
        zones: HitZones,
        key: String,
        name: String,
        x: Int,
        y: Int,
        label: String,
        icon: Char?,
        mouseX: Int,
        mouseY: Int,
        style: Widgets.Style = Widgets.Style.NORMAL,
        enabled: Boolean = true,
        w: Int = Widgets.buttonWidth(tr, label, icon),
        h: Int = WindowStyle.BTN_H,
    ): Int {
        val hovered = enabled && mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h
        val hover = Anim.bool(key to name, hovered, Anim.FAST)
        Widgets.button(context, tr, x, y, w, h, label, icon, style, hover, enabled = enabled)
        if (enabled) zones.add(name, x, y, w, h)
        if (hovered) context.requestCursor(Cursors.HAND)
        return w
    }

    /** Whether buttons with these labels and icons fit side by side in [room]; when not, a toolbar shows icons only. */
    fun fits(
        tr: Font,
        items: List<Pair<String, Char?>>,
        room: Int,
        gap: Int = 4,
    ): Boolean = items.sumOf { Widgets.buttonWidth(tr, it.first, it.second) } + gap * (items.size - 1).coerceAtLeast(0) <= room

    /** A quiet heading over a group of rows, with a count on the right when one is given. */
    fun section(
        context: GuiGraphicsExtractor,
        tr: Font,
        x: Int,
        y: Int,
        w: Int,
        label: String,
        count: Int? = null,
    ) {
        context.drawFontShadow(tr, label, x, y + (WindowStyle.SECTION_H - tr.lineHeight) / 2, Ui.textTertiary)
        if (count != null) {
            val text = "$count"
            Widgets.chip(context, tr, x + w - Widgets.chipWidth(tr, text), y + (WindowStyle.SECTION_H - tr.lineHeight - 2) / 2, tr.lineHeight + 2, text, Ui.textSecondary)
        }
    }

    /** The background of a list row: a wash under the cursor, the accent's when selected, with a bar at its side. */
    fun row(
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        selected: Boolean,
        hover: Float,
    ) {
        val r = Ui.controlRadius
        if (selected) {
            Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), r, Ui.accentSoft)
            Render2D.fillRounded(context, x + 1.5f, y + 4f, x + 3f, y + h - 4f, 0.75f, Ui.accent)
        } else if (hover > 0.01f) {
            Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), r, Ui.fade(Ui.hoverOverlay, hover))
        }
    }

    /** A sunken well for a list, with a quiet line of text when it is empty. */
    fun well(
        context: GuiGraphicsExtractor,
        tr: Font,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        empty: String?,
        emptyIcon: Char? = null,
    ) {
        if (h <= 0) return
        val r = Ui.controlRadius + 1f
        Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), r, Ui.surfaceSunken)
        Render2D.strokeRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), r, Ui.alpha(Ui.text, 0x10))
        if (empty == null) return
        val lines = Widgets.wrap(tr, empty, w - 16)
        val iconH = if (emptyIcon != null) Icons.SIZE + 5 else 0
        val blockH = iconH + lines.size * (tr.lineHeight + 2)
        var ty = y + (h - blockH) / 2
        if (ty < y + 4) ty = y + 4
        if (emptyIcon != null) {
            Icons.draw(context, tr, emptyIcon, x + (w - Icons.SIZE) / 2, ty, Ui.textDisabled)
            ty += iconH
        }
        for (line in lines) {
            context.drawFontShadow(tr, line, x + (w - tr.fontWidth(line)) / 2, ty, Ui.textTertiary)
            ty += tr.lineHeight + 2
        }
    }
}
