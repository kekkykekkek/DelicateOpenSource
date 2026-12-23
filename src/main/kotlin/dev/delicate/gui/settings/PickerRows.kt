package dev.delicate.gui.settings

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.gui.EntityTypes
import dev.delicate.gui.Panel
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.EntityListSetting
import dev.delicate.module.setting.FloatSetting
import dev.delicate.module.setting.IntSetting
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.Setting
import dev.delicate.render.ColorMath
import dev.delicate.render.ColorSource
import dev.delicate.render.Render2D
import dev.delicate.util.trimmedDecimal
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.KeyEvent
import kotlin.math.roundToInt
import kotlin.math.sign

/** A number: its name and value on top, a track underneath. Right-click types a value in. */
internal class SliderRow(
    setting: Setting<*>,
) : SettingRow<Setting<*>>(setting) {
    /** What has been typed while editing the number, or null when not typing. */
    private var typed: String? = null

    /** Still showing the old value as if selected: the first key replaces it rather than adding to it. */
    private var fresh = false

    // The track as it was grabbed, in screen pixels.
    private var dragScreenX = 0.0
    private var dragScreenW = 1.0

    private val fraction get() = (setting as? IntSetting)?.fraction ?: (setting as FloatSetting).fraction

    private fun text(): String = (setting as? IntSetting)?.value?.toString() ?: trimmedDecimal((setting as FloatSetting).value)

    private fun setFraction(f: Float) {
        when (setting) {
            is IntSetting -> setting.setFromFraction(f)
            is FloatSetting -> setting.setFromFraction(f)
            else -> {}
        }
    }

    override fun height(host: RowHost): Int = maxOf(Panel.SETTING_HEIGHT + EXTRA, host.font.lineHeight + BLOCK + 2)

    override fun paint(
        host: RowHost,
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mx: Double,
        my: Double,
    ) {
        val tr = host.font
        val dragging = host.dragging === this
        val editing = typed != null && host.focused === this
        val hot = maxOf(hover, if (dragging) 1f else 0f)
        val valueStr = if (editing) typed + RowKit.caret() else text()

        // The text and the track under it, centred in the row together.
        val textY = y + ((h - tr.lineHeight - BLOCK) / 2).coerceAtLeast(1)
        val valueRight = x + w - INSET
        val shownValue = Widgets.fitHead(tr, valueStr, (w * RowKit.VALUE_MAX_SHARE).toInt())
        val valueX = valueRight - tr.fontWidth(shownValue)
        RowKit.drawName(context, tr, setting.name, x, textY, valueX - RowKit.VALUE_GAP, hover, host.highlighted(setting))
        if (editing) {
            val boxH = tr.lineHeight + 2
            Render2D.fillRounded(context, valueX - 3f, textY - 1.5f, valueRight + 3f, textY - 1.5f + boxH, Ui.controlRadius, Ui.surfaceSunken)
            Render2D.strokeRounded(context, valueX - 3f, textY - 1.5f, valueRight + 3f, textY - 1.5f + boxH, Ui.controlRadius, Ui.accent)
        }
        val valueColor =
            when {
                editing && fresh -> Ui.accent
                editing -> RowKit.textOn
                else -> Ui.mix(RowKit.textOff, RowKit.textOn, hot)
            }
        context.drawFontShadow(tr, shownValue, valueX, textY, valueColor)

        val trackX = (x + INSET).toFloat()
        val trackRight = (x + w - INSET).toFloat()
        Widgets.slider(context, trackX, textY + tr.lineHeight + 4f, trackRight, fraction, hot, 1.5f)
        if (hover > 0.5f || dragging) context.requestCursor(Cursors.HAND)
    }

    /** Left sets the value where clicked and drags it; right starts typing a number in. */
    override fun click(
        host: RowHost,
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        button: Int,
    ) {
        if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
            typed = text()
            fresh = true
            host.focus(this)
            return
        }
        val trackX = x + INSET
        val trackW = (w - 2 * INSET).coerceAtLeast(1)
        setFraction(((mx - trackX) / trackW).toFloat())
        dragScreenX = host.projectX(trackX.toDouble())
        dragScreenW = trackW * host.uiScale.toDouble()
        host.startDrag(this)
    }

    override fun dragTo(
        host: RowHost,
        mx: Double,
        my: Double,
        screenX: Double,
    ) = setFraction(((screenX - dragScreenX) / dragScreenW).toFloat().coerceIn(0f, 1f))

    override val takesText get() = typed != null

    override fun charTyped(
        host: RowHost,
        text: String,
    ) {
        val buffer = (if (fresh) "" else typed) ?: return
        if (text.all { it.isDigit() || it == '.' || it == ',' || it == '-' } && buffer.length + text.length <= MAX_CHARS) {
            typed = buffer + text
            fresh = false
        }
    }

    override fun keyPressed(
        host: RowHost,
        input: KeyEvent,
    ) {
        val buffer = typed ?: return
        val start = if (fresh) "" else buffer
        when {
            input.isPaste() -> {
                typed = (start + host.clipboard.filter { it.isDigit() || it == '.' || it == ',' || it == '-' }).take(MAX_CHARS)
                fresh = false
            }

            input.key == InputConstants.KEY_BACKSPACE && buffer.isNotEmpty() -> {
                typed = buffer.dropLast(1)
                fresh = false
            }

            input.key == InputConstants.KEY_ESCAPE -> {
                typed = null
                host.focus(null)
            }

            input.key == InputConstants.KEY_RETURN || input.key == InputConstants.KEY_NUMPADENTER -> host.focus(null)
        }
    }

    /** Applies what was typed, clamped to the range; junk leaves the value alone. */
    override fun blur(keep: Boolean) {
        val buffer = typed ?: return
        typed = null
        if (!keep) return
        val parsed = buffer.replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() } ?: return
        when (setting) {
            is IntSetting -> setting.value = parsed.roundToInt().coerceIn(setting.min, setting.max)
            is FloatSetting -> setting.value = parsed.coerceIn(setting.min, setting.max)
            else -> {}
        }
    }

    private companion object {
        /** Horizontal inset of the track: in line with the setting's name and value. */
        const val INSET = RowKit.TEXT_INSET

        /** How much taller a slider row is than a plain one, for its track. */
        const val EXTRA = 4

        /** What the slider needs under its text: a gap and the track with its knob. */
        const val BLOCK = 7

        const val MAX_CHARS = 12
    }
}

/** A colour: its name and a swatch, opening into a saturation square, hue and alpha strips, and the palette sync. */
internal class ColorRow(
    setting: ColorSetting,
) : SettingRow<ColorSetting>(setting) {
    var expanded = false

    /** The hue the strip last set, kept while the colour is still the one it made; grey has no hue of its own. */
    private var hue = 0f
    private var hueFor = -1

    private enum class Part { SQUARE, HUE, ALPHA }

    private var dragging = Part.SQUARE

    // Where the picker was when grabbed.
    private var pickX = 0
    private var pickW = 1
    private var squareTop = 0
    private var squareH = 1

    /** A word shown on the row for a moment after Ctrl+C or Ctrl+V. */
    private var note = ""
    private var noteOk = true
    private var noteAt = 0L

    override fun height(host: RowHost): Int = if (expanded) Panel.SETTING_HEIGHT + Panel.PICKER_H + Panel.SETTING_HEIGHT * 3 else Panel.SETTING_HEIGHT

    override fun labelHeight(height: Int): Int = minOf(height, Panel.SETTING_HEIGHT)

    private fun shownHue(): Float {
        val c = setting.custom
        return if (c.rgb == hueFor) hue else ColorMath.rgbToHsv(c.r, c.g, c.b)[0]
    }

    private fun applyHsv(
        h: Float,
        s: Float,
        v: Float,
    ) {
        val rgb = ColorMath.hsvToRgb(h, s, v)
        setting.setRgb((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        hue = h
        hueFor = setting.custom.rgb
    }

    override fun paint(
        host: RowHost,
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mx: Double,
        my: Double,
    ) {
        val tr = host.font
        val shown = setting.value
        val col = setting.custom
        val rowH = Panel.SETTING_HEIGHT

        val chevronX = x + w - RowKit.RIGHT_INSET - Icons.SIZE + 2
        val swatchH = rowH - 7
        val swatchW = swatchH + 6
        val swatchX = chevronX - 3 - swatchW
        val textY = y + (rowH - tr.lineHeight) / 2
        val note = freshNote()
        val highlight = host.highlighted(setting)
        if (note == null) {
            RowKit.drawName(context, tr, setting.name, x, textY, swatchX - RowKit.VALUE_GAP, hover, highlight)
        } else {
            val noteX = swatchX - RowKit.VALUE_GAP - tr.fontWidth(note)
            RowKit.drawName(context, tr, setting.name, x, textY, noteX - RowKit.VALUE_GAP, hover, highlight)
            context.drawFontShadow(tr, note, noteX, textY, if (noteOk) Ui.accent else Ui.danger)
        }
        Widgets.swatch(context, swatchX, y + (rowH - swatchH) / 2, swatchW, swatchH, shown.argb, minOf(Ui.controlRadius, swatchH / 2f))
        Icons.draw(context, tr, if (expanded) Icons.CHEVRON_DOWN else Icons.CHEVRON_RIGHT, chevronX, y + (rowH - Icons.SIZE) / 2, Ui.mix(RowKit.textDim, RowKit.textOn, hover))

        if (!expanded) return

        val px1 = x + PICK_INSET
        val px2 = x + w - PICK_INSET
        val pw = px2 - px1
        val svTop = y + rowH + PICK_PAD
        val svBottom = y + rowH + Panel.PICKER_H - PICK_PAD
        val displayHue = shownHue()
        val r = Ui.controlRadius

        // Saturation runs left to right and brightness top to bottom. Two passes, each shaded along one axis, so the
        // quads' triangles show no seam.
        val hueArgb = argb(displayHue, 1f, 1f)
        Render2D.fillRoundedH(context, px1.toFloat(), svTop.toFloat(), px2.toFloat(), svBottom.toFloat(), r, 0xFFFFFFFF.toInt(), hueArgb)
        Render2D.fillRounded(context, px1.toFloat(), svTop.toFloat(), px2.toFloat(), svBottom.toFloat(), r, 0, 0xFF000000.toInt())
        Render2D.strokeRounded(context, px1.toFloat(), svTop.toFloat(), px2.toFloat(), svBottom.toFloat(), r, Ui.alpha(Ui.text, 0x30))

        val hsv = ColorMath.rgbToHsv(col.r, col.g, col.b)
        val dotX = px1 + hsv[1] * pw
        val dotY = svTop + (1f - hsv[2]) * (svBottom - svTop)
        marker(context, dotX, dotY, (0xFF shl 24) or col.rgb)

        // Hue, then alpha: pills across the middle of their rows.
        val stripH = 6f
        val hueY = y + rowH + Panel.PICKER_H + rowH / 2f
        val hueTop = hueY - stripH / 2f
        val hueBottom = hueY + stripH / 2f
        for (seg in 0 until HUE_STOPS) {
            val sx1 = px1 + pw.toFloat() * seg / HUE_STOPS
            val sx2 = px1 + pw.toFloat() * (seg + 1) / HUE_STOPS
            val c1 = argb(seg.toFloat() / HUE_STOPS, 1f, 1f)
            val c2 = argb((seg + 1).toFloat() / HUE_STOPS, 1f, 1f)
            val ends =
                when (seg) {
                    0 -> Render2D.CORNERS_LEFT
                    HUE_STOPS - 1 -> Render2D.CORNERS_RIGHT
                    else -> Render2D.CORNERS_NONE
                }
            Render2D.fillRoundedH(context, sx1, hueTop, sx2, hueBottom, stripH / 2f, c1, c2, ends)
        }
        marker(context, px1 + displayHue * pw, hueY, hueArgb)

        val alphaY = hueY + rowH
        val alphaTop = alphaY - stripH / 2f
        val rgb = col.rgb
        Widgets.swatch(context, px1, alphaTop.roundToInt(), pw, stripH.toInt(), rgb, stripH / 2f)
        Render2D.fillRoundedH(context, px1.toFloat(), alphaTop.roundToInt().toFloat(), px2.toFloat(), alphaTop.roundToInt() + stripH, stripH / 2f, rgb, (0xFF shl 24) or rgb)
        marker(context, px1 + col.a / 255f * pw, alphaY, (0xFF shl 24) or rgb)

        // Sync: which palette entry, if any, this colour follows.
        val sy = y + rowH + Panel.PICKER_H + rowH * 2
        val syncHovered = mx >= x && mx < x + w && my >= sy && my < sy + rowH
        val sourceY = sy + (rowH - tr.lineHeight) / 2
        context.drawFontShadow(tr, "Sync", x + RowKit.TEXT_INSET, sourceY, if (syncHovered) RowKit.textOn else RowKit.setText)
        val label = setting.source.display
        val labelColor = if (setting.source == ColorSource.CUSTOM) RowKit.textDim else Ui.accent
        val arrowX = x + w - RowKit.RIGHT_INSET - Icons.SIZE + 2
        context.drawFontShadow(tr, label, arrowX - 1 - tr.fontWidth(label), sourceY, labelColor)
        Icons.draw(context, tr, Icons.CHEVRON_RIGHT, arrowX, sy + (rowH - Icons.SIZE) / 2, Ui.fade(labelColor, 0.6f))
    }

    /** A picker's handle: a ring of white around the colour it sits on. */
    private fun marker(
        context: GuiGraphicsExtractor,
        cx: Float,
        cy: Float,
        argb: Int,
    ) {
        Render2D.softShadow(context, cx - 3.5f, cy - 3.5f, cx + 3.5f, cy + 3.5f, 3.5f, 1.5f, 0x60000000)
        Render2D.disc(context, cx, cy, 7f, 0xFFFFFFFF.toInt())
        Render2D.disc(context, cx, cy, 4.5f, argb)
    }

    /** The name row opens and shuts the picker, the Sync row steps through the palette, the rest pick and drag. */
    override fun click(
        host: RowHost,
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        button: Int,
    ) {
        val rowH = Panel.SETTING_HEIGHT
        val rel = (my - y).toInt() - rowH
        if (rel < 0) {
            expanded = !expanded
            return
        }
        if (rel >= Panel.PICKER_H + rowH * 2) {
            val order = ColorSource.entries
            setting.source = order[(setting.source.ordinal + 1) % order.size]
            return
        }
        // The square and strips are inset from the column's sides, so map across them, not the column.
        pickX = x + PICK_INSET
        pickW = (w - PICK_INSET * 2).coerceAtLeast(1)
        squareTop = y + rowH + PICK_PAD
        squareH = Panel.PICKER_H - PICK_PAD * 2
        dragging =
            when {
                rel < Panel.PICKER_H -> Part.SQUARE
                rel < Panel.PICKER_H + rowH -> Part.HUE
                else -> Part.ALPHA
            }
        dragTo(host, mx, my, 0.0)
        host.startDrag(this)
    }

    override fun dragTo(
        host: RowHost,
        mx: Double,
        my: Double,
        screenX: Double,
    ) {
        val f = ((mx - pickX) / pickW).toFloat().coerceIn(0f, 1f)
        val c = setting.custom
        when (dragging) {
            Part.SQUARE -> applyHsv(shownHue(), f, (1f - (my - squareTop) / squareH).toFloat().coerceIn(0f, 1f))

            Part.HUE -> {
                val hsv = ColorMath.rgbToHsv(c.r, c.g, c.b)
                applyHsv(f, hsv[1], hsv[2])
            }

            Part.ALPHA -> setting.setAlpha((f * 255).toInt())
        }
    }

    /** Puts the colour, as it shows right now, on the clipboard: `#RRGGBB`, with `AA` after when see-through. */
    fun copy(host: RowHost) {
        val c = setting.value
        val hex = if (c.a == 0xFF) "#%02X%02X%02X".format(c.r, c.g, c.b) else "#%02X%02X%02X%02X".format(c.r, c.g, c.b, c.a)
        host.clipboard = hex
        note("Copied $hex", true)
    }

    /** Sets the own colour from the clipboard and takes it off the palette, so the pasted colour shows. */
    fun paste(host: RowHost) {
        val pasted = parseColor(host.clipboard, setting.custom.a)
        if (pasted == null) {
            note("Not a colour", false)
            return
        }
        setting.setCustom(pasted)
        setting.source = ColorSource.CUSTOM
        note("Pasted", true)
    }

    private fun note(
        text: String,
        ok: Boolean,
    ) {
        note = text
        noteOk = ok
        noteAt = System.currentTimeMillis()
    }

    private fun freshNote(): String? = if (note.isNotEmpty() && System.currentTimeMillis() - noteAt < NOTE_MS) note else null

    companion object {
        /** Told on every colour's tooltip, since nothing else on the row shows it. */
        const val CLIPBOARD_HINT = "Hover and press Ctrl+C to copy it as hex, or Ctrl+V to paste one in."

        private const val HUE_STOPS = 6

        /** Inset of the picker's square and strips from the column's sides. */
        private const val PICK_INSET = 9

        /** Space above and below the picker's square. */
        private const val PICK_PAD = 2

        /** How long the row says Copied or Pasted. */
        private const val NOTE_MS = 1200L

        private fun argb(
            h: Float,
            s: Float,
            v: Float,
        ): Int = (0xFF shl 24) or ColorMath.hsvToRgb(h, s, v)

        /**
         * Parses a pasted colour: `#RGB`, `#RRGGBB`, `#RRGGBBAA` (the `#` optional), `0xAARRGGBB`, `0xRRGGBB`, or `r,
         * g, b[, a]`, also inside `rgb(...)`. A form without alpha keeps [alpha]. Null when nothing matches.
         */
        fun parseColor(
            text: String,
            alpha: Int,
        ): ModColor? {
            val raw = text.trim()
            if (raw.isEmpty()) return null

            // `rgb(r, g, b)` as CSS writes it reads the same as the bare numbers.
            val listed = if (raw.contains('(')) raw.substringAfter('(').substringBefore(')') else raw
            val numbers = listed.split(',', ' ', ';').filter { it.isNotBlank() }
            if (numbers.size in 3..4 && numbers.all { part -> part.trim().toIntOrNull()?.let { it in 0..255 } == true }) {
                val n = numbers.map { it.trim().toInt() }
                return ModColor(n[0], n[1], n[2], n.getOrElse(3) { alpha })
            }

            val code = raw.startsWith("0x", ignoreCase = true)
            val hex = if (code) raw.substring(2) else raw.removePrefix("#")
            if (hex.isEmpty() || hex.length > 8 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
            val v = hex.toLong(16)
            fun byte(shift: Int) = ((v shr shift) and 0xFF).toInt()
            return when {
                hex.length == 3 && !code -> {
                    fun nibble(shift: Int) = ((v shr shift) and 0xF).toInt() * 17
                    ModColor(nibble(8), nibble(4), nibble(0), alpha)
                }

                hex.length == 6 -> ModColor(byte(16), byte(8), byte(0), alpha)

                hex.length == 8 && code -> ModColor(byte(16), byte(8), byte(0), byte(24))

                hex.length == 8 -> ModColor(byte(24), byte(16), byte(8), byte(0))

                else -> null
            }
        }
    }
}

/** A registry list: "N selected", opening into a filter, All/None and a checklist that scrolls. */
internal class ListRow(
    setting: EntityListSetting,
) : SettingRow<EntityListSetting>(setting) {
    var expanded = false

    /** The entries the filter lets through, in checklist order. */
    private fun matches(): List<EntityTypes.Entry> = EntityTypes.matching(setting.kind, setting.filter.value)

    private val filterRow get() = SettingRows.of(setting.filter) as TextRow

    override fun height(host: RowHost): Int = if (expanded) Panel.SETTING_HEIGHT * (3 + matches().size.coerceIn(1, ROWS)) else Panel.SETTING_HEIGHT

    override fun labelHeight(height: Int): Int = minOf(height, Panel.SETTING_HEIGHT)

    override fun paint(
        host: RowHost,
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mx: Double,
        my: Double,
    ) {
        val tr = host.font
        val rowH = Panel.SETTING_HEIGHT
        val textY = y + (rowH - tr.lineHeight) / 2

        val chevronX = x + w - RowKit.RIGHT_INSET - Icons.SIZE + 2
        val count = "${setting.value.size} selected"
        val countX = chevronX - 2 - tr.fontWidth(count)
        RowKit.drawName(context, tr, setting.name, x, textY, countX - RowKit.VALUE_GAP, hover, host.highlighted(setting))
        context.drawFontShadow(tr, count, countX, textY, if (setting.value.isEmpty()) RowKit.textDim else Ui.accent)
        Icons.draw(context, tr, if (expanded) Icons.CHEVRON_DOWN else Icons.CHEVRON_RIGHT, chevronX, y + (rowH - Icons.SIZE) / 2, Ui.mix(RowKit.textDim, RowKit.textOn, hover))
        if (!expanded) return

        filterRow.draw(host, context, x, y + rowH, w, mx, my)

        val actionsY = y + rowH * 2
        val actionsTextY = actionsY + (rowH - tr.lineHeight) / 2
        val half = x + w / 2
        val hoverActions = my >= actionsY && my < actionsY + rowH && mx >= x && mx < x + w
        context.drawFontShadow(tr, "All", x + RowKit.TEXT_INSET, actionsTextY, if (hoverActions && mx < half) Ui.accent else RowKit.setText)
        context.drawFontShadow(tr, "None", x + w - RowKit.RIGHT_INSET - tr.fontWidth("None"), actionsTextY, if (hoverActions && mx >= half) Ui.accent else RowKit.setText)

        val matches = matches()
        setting.scroll = setting.scroll.coerceIn(0, (matches.size - ROWS).coerceAtLeast(0))
        val listY = actionsY + rowH
        val shown = matches.size.coerceIn(1, ROWS)
        for (i in 0 until shown) {
            val ry = listY + i * rowH
            val ty = ry + (rowH - tr.lineHeight) / 2
            val entry = matches.getOrNull(setting.scroll + i)
            if (entry == null) {
                context.drawFontShadow(tr, "No match", x + RowKit.TEXT_INSET, ty, RowKit.textDim)
                continue
            }

            val on = entry.id in setting
            val hovered = my >= ry && my < ry + rowH && mx >= x && mx < x + w
            if (hovered) Render2D.fill(context, x + 5f, ry.toFloat(), x + w - 3f, (ry + rowH).toFloat(), Ui.hoverOverlay)
            val box = rowH - 7
            val boxX = x + w - RowKit.RIGHT_INSET - box
            Widgets.checkbox(context, tr, boxX, ry + (rowH - box) / 2, box, if (on) 1f else 0f, if (hovered) 1f else 0f)
            RowKit.drawNameColored(context, tr, entry.name, x, ty, boxX - RowKit.VALUE_GAP, if (on || hovered) RowKit.textOn else RowKit.textDim)
        }

        // A thin bar on the right when the list scrolls.
        if (matches.size > ROWS) {
            Widgets.scrollbar(
                context,
                x + w - 3f,
                listY.toFloat(),
                (listY + shown * rowH).toFloat(),
                matches.size.toFloat(),
                ROWS.toFloat(),
                setting.scroll.toFloat(),
                1f,
                1.5f,
            )
        }
    }

    /** Which row of the opened list [my] falls on: 0 the name, 1 the filter, 2 All/None, then the checklist. */
    private fun rowAt(
        y: Int,
        my: Double,
    ) = (my - y).toInt() / Panel.SETTING_HEIGHT

    override fun click(
        host: RowHost,
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        button: Int,
    ) {
        when (val row = rowAt(y, my)) {
            0 -> expanded = !expanded

            1 -> filterRow.edit(host)

            2 -> {
                val ids = matches().map { it.id }
                setting.value = if (mx < x + w / 2) setting.value + ids else setting.value - ids.toSet()
            }

            else -> matches().getOrNull(setting.scroll + row - 3)?.let { setting.toggle(it.id) }
        }
    }

    /** Over the checklist the wheel scrolls the list, not the column. */
    override fun scroll(
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        vertical: Double,
    ): Boolean {
        if (!expanded || rowAt(y, my) < 3) return false
        val max = (matches().size - ROWS).coerceAtLeast(0)
        setting.scroll = (setting.scroll - vertical.sign.toInt()).coerceIn(0, max)
        return true
    }

    private companion object {
        /** Checklist rows an open list shows before it scrolls. */
        const val ROWS = 8
    }
}
