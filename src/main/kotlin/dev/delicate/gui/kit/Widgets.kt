package dev.delicate.gui.kit

import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.drawFontShadowMono
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.font.monoWidth
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The controls every Delicate menu shares: panels, switches, sliders, buttons, fields, chips, tabs, scrollbars and
 * tooltips.
 */
object Widgets {
    enum class Style { NORMAL, PRIMARY, DANGER, GHOST }

    /** A panel or window: soft shadow, fill, hairline outline. */
    fun panel(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        radius: Float = Ui.radius.toFloat(),
        fill: Int = Ui.surface,
        outline: Int = Ui.outline,
        shadow: Boolean = true,
    ) {
        Render2D.batch {
            if (shadow) Render2D.softShadow(context, x1.toFloat(), y1 + 1f, x2.toFloat(), y2 + 1f, radius, Ui.SHADOW_BLUR, Ui.shadow)
            Render2D.fillRounded(context, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), radius, fill)
        }
        Render2D.strokeRounded(context, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), radius, outline)
    }

    /** A rule one screen pixel thick across a panel, from [x1] to [x2] at [y]. */
    fun separator(
        context: GuiGraphicsExtractor,
        x1: Int,
        x2: Int,
        y: Int,
        color: Int = Ui.separator,
    ) {
        val px = Render2D.pixel(context)
        Render2D.fill(context, x1.toFloat(), y.toFloat(), x2.toFloat(), y + px, color)
    }

    /**
     * An on/off switch in a [w] by [h] box: a pill track and a round knob. [on] runs from 0 (off) to 1 (on) so it
     * can slide; [hover] lifts it slightly.
     */
    fun switch(
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        on: Float,
        hover: Float = 0f,
        enabled: Boolean = true,
    ) {
        val t = on.coerceIn(0f, 1f)
        val off = Ui.mix(Ui.alpha(Ui.text, 0x2E), Ui.alpha(Ui.text, 0x40), hover)
        val track = Ui.mix(off, Ui.accent, t)
        val r = h / 2f
        Render2D.batch {
            Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), r, if (enabled) track else Ui.fade(track, 0.45f))
            val inset = (h * 0.16f).coerceAtLeast(1f)
            val knob = h - inset * 2f
            val kx = x + inset + (w - inset * 2f - knob) * t
            val knobColor = Ui.mix(0xFFE8E8F0.toInt(), 0xFFFFFFFF.toInt(), t)
            Render2D.softShadow(context, kx, y + inset + 0.3f, kx + knob, y + inset + knob + 0.3f, knob / 2f, 1.2f, 0x50000000)
            Render2D.fillRounded(context, kx, y + inset, kx + knob, y + inset + knob, knob / 2f, if (enabled) knobColor else Ui.fade(knobColor, 0.6f))
        }
    }

    /**
     * A slider track from [x1] to [x2] centred on [cy]: the filled part in the accent, a knob at [fraction] that grows
     * while [hot] (hovered or dragged).
     */
    fun slider(
        context: GuiGraphicsExtractor,
        x1: Float,
        cy: Float,
        x2: Float,
        fraction: Float,
        hot: Float,
        thickness: Float = 2f,
    ) {
        val f = fraction.coerceIn(0f, 1f)
        val half = thickness / 2f
        val fillX = x1 + (x2 - x1) * f
        Render2D.batch {
            Render2D.fillRounded(context, x1, cy - half, x2, cy + half, half, Ui.alpha(Ui.text, 0x2A))
            if (fillX > x1 + 0.01f) Render2D.fillRounded(context, x1, cy - half, fillX, cy + half, half, Ui.accent)
            val d = thickness * (2.6f + 0.9f * hot.coerceIn(0f, 1f))
            if (hot > 0.01f) Render2D.disc(context, fillX, cy, d + 3f * hot, Ui.fade(Ui.accent, 0.28f * hot))
            Render2D.disc(context, fillX, cy, d, 0xFFFFFFFF.toInt())
        }
    }

    /** Width a [button] needs for [label] and an optional icon. */
    fun buttonWidth(
        font: Font,
        label: String,
        icon: Char? = null,
        pad: Int = 7,
    ): Int {
        val iconW = if (icon != null) Icons.SIZE + if (label.isEmpty()) 0 else 4 else 0
        return pad * 2 + iconW + if (label.isEmpty()) 0 else font.fontWidth(label)
    }

    /** A rounded button with a label, an icon, or both, centred. */
    fun button(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        label: String,
        icon: Char? = null,
        style: Style = Style.NORMAL,
        hover: Float = 0f,
        pressed: Boolean = false,
        enabled: Boolean = true,
    ) {
        val r = Ui.controlRadius
        val (fill, line, ink) =
            when (style) {
                Style.PRIMARY -> Triple(Ui.mix(Ui.accent, Ui.accentHover, hover), 0, Ui.onAccent)
                Style.DANGER -> Triple(Ui.mix(Ui.alpha(Ui.danger, 0x30), Ui.alpha(Ui.danger, 0x55), hover), Ui.alpha(Ui.danger, 0x80), Ui.mix(Ui.danger, 0xFFFFFFFF.toInt(), 0.35f))
                Style.GHOST -> Triple(Ui.fade(Ui.hoverOverlay, hover), 0, Ui.mix(Ui.textSecondary, Ui.textPrimary, hover))
                Style.NORMAL -> Triple(Ui.mix(Ui.surfaceRaised, Ui.mix(Ui.surfaceRaised, Ui.text, 0.08f), hover), Ui.controlOutline, Ui.mix(Ui.textSecondary, Ui.textPrimary, hover))
            }
        val fade = if (enabled) 1f else 0.4f
        val x2 = (x + w).toFloat()
        val y2 = (y + h).toFloat()
        val sink = if (pressed && enabled) 0.5f else 0f
        Render2D.fillRounded(context, x.toFloat(), y + sink, x2, y2 + sink, r, Ui.fade(fill, fade))
        if (line != 0) Render2D.strokeRounded(context, x.toFloat(), y + sink, x2, y2 + sink, r, Ui.fade(line, fade))

        val color = Ui.fade(ink, fade)
        val iconW = if (icon != null) Icons.SIZE + if (label.isEmpty()) 0 else 4 else 0
        val contentW = iconW + if (label.isEmpty()) 0 else font.fontWidth(label)
        var cx = x + (w - contentW) / 2
        val ty = y + (h - font.lineHeight) / 2 + if (sink > 0f) 1 else 0
        if (icon != null) {
            Icons.draw(context, font, icon, cx, y + (h - Icons.SIZE) / 2, color)
            cx += iconW
        }
        if (label.isNotEmpty()) context.drawFontShadow(font, label, cx, ty, color)
    }

    /** A small round icon-only button, for window and row actions. */
    fun iconButton(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        size: Int,
        icon: Char,
        hover: Float,
        color: Int = Ui.textSecondary,
        hoverColor: Int = Ui.textPrimary,
    ) {
        if (hover > 0.01f) Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + size).toFloat(), (y + size).toFloat(), Ui.controlRadius, Ui.fade(Ui.hoverOverlay, hover))
        Icons.draw(context, font, icon, x + (size - Icons.SIZE) / 2, y + (size - Icons.SIZE) / 2, Ui.mix(color, hoverColor, hover))
    }

    /**
     * A text field: a sunken box with the text (or a dimmed [placeholder]) and, while [focused], an accent outline and
     * a blinking caret after the text. Returns the x the caret is drawn at.
     */
    fun field(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        text: String,
        placeholder: String,
        focused: Boolean,
        hover: Float = 0f,
        icon: Char? = null,
        mono: Boolean = false,
    ) {
        val r = Ui.controlRadius
        val x2 = (x + w).toFloat()
        val y2 = (y + h).toFloat()
        // A soft ring of the accent around a focused field; the fill then covers its middle.
        if (focused) Render2D.softShadow(context, x.toFloat(), y.toFloat(), x2, y2, r, 3f, Ui.alpha(Ui.accent, 0x40))
        Render2D.fillRounded(context, x.toFloat(), y.toFloat(), x2, y2, r, Ui.surfaceSunken)
        val outline =
            when {
                focused -> Ui.accent
                else -> Ui.mix(Ui.controlOutline, Ui.alpha(Ui.text, 0x40), hover)
            }
        Render2D.strokeRounded(context, x.toFloat(), y.toFloat(), x2, y2, r, outline)

        var tx = x + 5
        val ty = y + (h - font.lineHeight) / 2
        if (icon != null) {
            Icons.draw(context, font, icon, tx, y + (h - Icons.SIZE) / 2, if (focused) Ui.accent else Ui.textTertiary)
            tx += Icons.SIZE + 4
        }
        val room = x + w - 5 - tx
        val empty = text.isEmpty()
        if (empty && !focused) {
            context.drawFontShadow(font, fitHead(font, placeholder, room), tx, ty, Ui.textTertiary)
            return
        }
        // While typing the end stays in view, where the caret is.
        val shown = if (focused) fitTail(font, text, room - 2, mono) else fitHead(font, text, room)
        if (mono) context.drawFontShadowMono(font, shown, tx, ty, Ui.textPrimary) else context.drawFontShadow(font, shown, tx, ty, Ui.textPrimary)
        if (focused && (System.currentTimeMillis() / CARET_BLINK_MS) % 2 == 0L) {
            val cx = tx + (if (mono) font.monoWidth(shown) else font.fontWidth(shown)) + 1
            val px = Render2D.pixel(context)
            Render2D.fill(context, cx.toFloat(), ty - 0.5f, cx + px * 1.5f, ty + font.lineHeight - 0.5f, Ui.accent)
        }
    }

    /** Width of a [chip] showing [text]. */
    fun chipWidth(
        font: Font,
        text: String,
        mono: Boolean = false,
    ): Int = (if (mono) font.monoWidth(text) else font.fontWidth(text)) + CHIP_PAD * 2

    /** A small rounded label: a key bind, a count, a tag. */
    fun chip(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        h: Int,
        text: String,
        color: Int = Ui.textSecondary,
        fill: Int = Ui.alpha(Ui.text, 0x14),
        mono: Boolean = false,
    ) {
        val w = chipWidth(font, text, mono)
        Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), minOf(Ui.controlRadius, h / 2f), fill)
        val ty = y + (h - font.lineHeight) / 2
        if (mono) context.drawFontShadowMono(font, text, x + CHIP_PAD, ty, color) else context.drawFontShadow(font, text, x + CHIP_PAD, ty, color)
    }

    /** A rounded check box, ticked as [on] runs to 1. */
    fun checkbox(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        size: Int,
        on: Float,
        hover: Float = 0f,
    ) {
        val r = minOf(Ui.controlRadius, size / 3f)
        val x2 = (x + size).toFloat()
        val y2 = (y + size).toFloat()
        val empty = Ui.mix(Ui.alpha(Ui.text, 0x18), Ui.alpha(Ui.text, 0x28), hover)
        Render2D.fillRounded(context, x.toFloat(), y.toFloat(), x2, y2, r, Ui.mix(empty, Ui.accent, on))
        if (on < 0.99f) Render2D.strokeRounded(context, x.toFloat(), y.toFloat(), x2, y2, r, Ui.fade(Ui.alpha(Ui.text, 0x40), 1f - on))
        if (on > 0.05f) Icons.draw(context, font, Icons.CHECK, x + (size - Icons.SIZE) / 2, y + (size - Icons.SIZE) / 2, Ui.fade(Ui.onAccent, on))
    }

    /**
     * Tabs that share one rounded track, with a highlight that slides to the chosen one. [selected] is fractional
     * while it slides; [hovered] is the index under the cursor or -1.
     */
    fun segmented(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        labels: List<String>,
        selected: Float,
        hovered: Int,
        chosen: Int,
    ) {
        if (labels.isEmpty()) return
        val r = Ui.controlRadius
        Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), r + 1f, Ui.surfaceSunken)
        val seg = w.toFloat() / labels.size
        val sx = x + seg * selected
        Render2D.fillRounded(context, sx + 1.5f, y + 1.5f, sx + seg - 1.5f, y + h - 1.5f, r, Ui.surfaceRaised)
        Render2D.strokeRounded(context, sx + 1.5f, y + 1.5f, sx + seg - 1.5f, y + h - 1.5f, r, Ui.controlOutline)
        labels.forEachIndexed { i, label ->
            val left = x + (seg * i).toInt()
            val right = x + (seg * (i + 1)).toInt()
            val color =
                when {
                    i == chosen -> Ui.textPrimary
                    i == hovered -> Ui.mix(Ui.textSecondary, Ui.textPrimary, 0.6f)
                    else -> Ui.textTertiary
                }
            val shown = fitHead(font, label, right - left - 6)
            context.drawFontShadow(font, shown, left + (right - left - font.fontWidth(shown)) / 2, y + (h - font.lineHeight) / 2, color)
        }
    }

    /** Which of [count] segments of a [segmented] control at [x] wide [w] the point [mx] falls in, or -1. */
    fun segmentAt(
        x: Int,
        w: Int,
        count: Int,
        mx: Double,
    ): Int {
        if (count <= 0 || mx < x || mx >= x + w) return -1
        return ((mx - x) / (w.toDouble() / count)).toInt().coerceIn(0, count - 1)
    }

    /** A thin rounded scrollbar thumb in the strip [x, x + width) from [top] to [bottom]; nothing when it all fits. */
    fun scrollbar(
        context: GuiGraphicsExtractor,
        x: Float,
        top: Float,
        bottom: Float,
        content: Float,
        viewport: Float,
        scroll: Float,
        alpha: Float,
        width: Float = 2f,
    ) {
        if (content <= viewport || viewport <= 0f || alpha <= 0.01f) return
        val track = bottom - top
        if (track <= 4f) return
        val thumb = (track * viewport / content).coerceIn(10f.coerceAtMost(track), track)
        val max = content - viewport
        val y = top + (track - thumb) * (scroll / max).coerceIn(0f, 1f)
        Render2D.fillRounded(context, x, y, x + width, y + thumb, width / 2f, Ui.fade(Ui.alpha(Ui.text, 0x60), alpha))
    }

    /** A colour sample with a chequerboard behind it, so a see-through colour reads as one. */
    fun swatch(
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        argb: Int,
        radius: Float = Ui.controlRadius,
    ) {
        val x2 = (x + w).toFloat()
        val y2 = (y + h).toFloat()
        if (Render2D.alphaOf(argb) < 255) {
            Render2D.fillRounded(context, x.toFloat(), y.toFloat(), x2, y2, radius, 0xFFCFCFD6.toInt())
            val cell = maxOf(2, h / 3)
            Render2D.pushScissor(context, x, y, x + w, y + h)
            var row = 0
            var cy = y
            while (cy < y + h) {
                var cx = x + if (row % 2 == 0) 0 else cell
                while (cx < x + w) {
                    Render2D.rect(context, cx, cy, minOf(cx + cell, x + w), minOf(cy + cell, y + h), 0xFF8E8E98.toInt())
                    cx += cell * 2
                }
                cy += cell
                row++
            }
            Render2D.popScissor(context)
        }
        Render2D.fillRounded(context, x.toFloat(), y.toFloat(), x2, y2, radius, argb)
        Render2D.strokeRounded(context, x.toFloat(), y.toFloat(), x2, y2, radius, Ui.alpha(Ui.text, 0x30))
    }

    /** Tooltip size for [title] over [lines]. */
    fun tooltipSize(
        font: Font,
        title: String,
        lines: List<String>,
    ): Pair<Int, Int> {
        val w = maxOf(font.fontWidth(title), lines.maxOfOrNull { font.fontWidth(it) } ?: 0) + TIP_PAD * 2
        val h = TIP_PAD * 2 + font.lineHeight + if (lines.isEmpty()) 0 else 3 + lines.size * TIP_LINE_H
        return w to h
    }

    /** A tooltip box at ([x], [y]): a title, then wrapped body lines in a quieter tone. */
    fun tooltip(
        context: GuiGraphicsExtractor,
        font: Font,
        x: Int,
        y: Int,
        title: String,
        lines: List<String>,
        alpha: Float,
    ) {
        val (w, h) = tooltipSize(font, title, lines)
        val x2 = (x + w).toFloat()
        val y2 = (y + h).toFloat()
        val r = Ui.controlRadius + 1f
        Render2D.batch {
            Render2D.softShadow(context, x.toFloat(), y + 1f, x2, y2 + 1f, r, 6f, Ui.fade(Ui.shadow, alpha))
            Render2D.fillRounded(context, x.toFloat(), y.toFloat(), x2, y2, r, Ui.fade(Ui.surfaceOverlay, alpha))
        }
        Render2D.strokeRounded(context, x.toFloat(), y.toFloat(), x2, y2, r, Ui.fade(Ui.outline, alpha))
        context.drawFontShadow(font, title, x + TIP_PAD, y + TIP_PAD, Ui.fade(Ui.textPrimary, alpha))
        lines.forEachIndexed { i, line ->
            context.drawFontShadow(font, line, x + TIP_PAD, y + TIP_PAD + font.lineHeight + 3 + i * TIP_LINE_H, Ui.fade(Ui.textSecondary, alpha))
        }
    }

    /** Greedy word wrap to [maxWidth]. */
    fun wrap(
        font: Font,
        text: String,
        maxWidth: Int,
    ): List<String> {
        if (text.isEmpty()) return emptyList()
        if ('\n' in text) return text.split('\n').flatMap { wrap(font, it, maxWidth).ifEmpty { listOf("") } }
        if (font.fontWidth(text) <= maxWidth) return listOf(text)
        val lines = ArrayList<String>()
        var line = ""
        for (word in text.split(' ')) {
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (line.isNotEmpty() && font.fontWidth(candidate) > maxWidth) {
                lines.add(line)
                line = word
            } else {
                line = candidate
            }
        }
        if (line.isNotEmpty()) lines.add(line)
        return lines
    }

    /** The longest start of [text] that fits [width], with an ellipsis when cut. */
    fun fitHead(
        font: Font,
        text: String,
        width: Int,
    ): String {
        if (font.fontWidth(text) <= width) return text
        var end = text.length
        while (end > 0 && font.fontWidth(text.substring(0, end).trimEnd() + "…") > width) end--
        return if (end == 0) "" else text.substring(0, end).trimEnd() + "…"
    }

    /** The longest end of [text] that fits [width]. */
    fun fitTail(
        font: Font,
        text: String,
        width: Int,
        mono: Boolean = false,
    ): String {
        var start = 0
        while (start < text.length && (if (mono) font.monoWidth(text.substring(start)) else font.fontWidth(text.substring(start))) > width) start++
        return text.substring(start)
    }

    const val CARET_BLINK_MS = 530L
    const val CHIP_PAD = 3
    const val TIP_PAD = 6
    const val TIP_LINE_H = 11
}
