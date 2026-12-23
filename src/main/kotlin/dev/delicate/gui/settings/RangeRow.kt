package dev.delicate.gui.settings

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.gui.Panel
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.module.setting.RangeSetting
import dev.delicate.render.Render2D
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.KeyEvent
import kotlin.math.abs

/**
 * A span: its name and "low-high" above one track with a handle at each end. A press drags the nearer handle, and
 * handles never cross. Right-click types a span.
 */
internal class RangeRow(
    setting: RangeSetting,
) : SettingRow<RangeSetting>(setting) {
    private enum class End { LOW, HIGH }

    /** The handle being dragged; null while both sit together and the drag has not yet shown which way it goes. */
    private var grabbed: End? = null

    /** What has been typed while editing the span, or null when not typing. */
    private var typed: String? = null

    /** Still showing the old span as if selected: the first key replaces it rather than adding to it. */
    private var fresh = false

    // The track as it was grabbed, in screen pixels.
    private var dragScreenX = 0.0
    private var dragScreenW = 1.0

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
        val valueStr = if (editing) typed + RowKit.caret() else setting.format()

        // The text and the track under it, centred in the row together, as on a one-handle slider.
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
        // The handle a press would take glows while hovered; the one held glows while dragged.
        val lit =
            if (dragging) {
                grabbed
            } else {
                nearer(((mx - trackX) / (trackRight - trackX).coerceAtLeast(1f)).toFloat())
            }
        val glow = if (dragging) 1f else hover
        val lowHot = if (lit == End.HIGH) 0f else glow
        val highHot = if (lit == End.LOW) 0f else glow
        track(context, trackX, textY + tr.lineHeight + 4f, trackRight, lowHot, highHot)
        if (hot > 0.5f) context.requestCursor(Cursors.HAND)
    }

    /** The track drawn the way [Widgets.slider] draws one, with the accent between the two handles instead of from the left. */
    private fun track(
        context: GuiGraphicsExtractor,
        x1: Float,
        cy: Float,
        x2: Float,
        lowHot: Float,
        highHot: Float,
    ) {
        val half = THICKNESS / 2f
        val lowX = x1 + (x2 - x1) * setting.fractionOf(setting.low).coerceIn(0f, 1f)
        val highX = x1 + (x2 - x1) * setting.fractionOf(setting.high).coerceIn(0f, 1f)
        Render2D.batch {
            Render2D.fillRounded(context, x1, cy - half, x2, cy + half, half, Ui.alpha(Ui.text, 0x2A))
            if (highX > lowX + 0.01f) Render2D.fillRounded(context, lowX, cy - half, highX, cy + half, half, Ui.accent)
            knob(context, lowX, cy, lowHot)
            knob(context, highX, cy, highHot)
        }
    }

    private fun knob(
        context: GuiGraphicsExtractor,
        cx: Float,
        cy: Float,
        hot: Float,
    ) {
        val h = hot.coerceIn(0f, 1f)
        val d = THICKNESS * (2.6f + 0.9f * h)
        if (h > 0.01f) Render2D.disc(context, cx, cy, d + 3f * h, Ui.fade(Ui.accent, 0.28f * h))
        Render2D.disc(context, cx, cy, d, 0xFFFFFFFF.toInt())
    }

    /**
     * The handle nearer [f] along the track. When they are equally near, the side [f] is on decides; null means it lies
     * on both.
     */
    private fun nearer(f: Float): End? {
        val lowF = setting.fractionOf(setting.low)
        val highF = setting.fractionOf(setting.high)
        val toLow = abs(f - lowF)
        val toHigh = abs(f - highF)
        return when {
            toLow < toHigh -> End.LOW
            toHigh < toLow -> End.HIGH
            f > highF -> End.HIGH
            f < lowF -> End.LOW
            else -> null
        }
    }

    /** Moves the grabbed handle to [f]; an undecided grab takes whichever handle that direction leads to. */
    private fun moveTo(f: Float) {
        val v = setting.valueAt(f)
        if (grabbed == null) {
            grabbed =
                when {
                    v > setting.high -> End.HIGH
                    v < setting.low -> End.LOW
                    else -> return
                }
        }
        if (grabbed == End.LOW) setting.setLow(v) else setting.setHigh(v)
    }

    /** Left grabs the nearer handle, moves it where clicked and drags it; right starts typing a span in. */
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
            typed = setting.format()
            fresh = true
            host.focus(this)
            return
        }
        val trackX = x + INSET
        val trackW = (w - 2 * INSET).coerceAtLeast(1)
        val f = ((mx - trackX) / trackW).toFloat().coerceIn(0f, 1f)
        grabbed = nearer(f)
        moveTo(f)
        dragScreenX = host.projectX(trackX.toDouble())
        dragScreenW = trackW * host.uiScale.toDouble()
        host.startDrag(this)
    }

    override fun dragTo(
        host: RowHost,
        mx: Double,
        my: Double,
        screenX: Double,
    ) = moveTo(((screenX - dragScreenX) / dragScreenW).toFloat().coerceIn(0f, 1f))

    override val takesText get() = typed != null

    override fun charTyped(
        host: RowHost,
        text: String,
    ) {
        val buffer = (if (fresh) "" else typed) ?: return
        if (text.all(::typeable) && buffer.length + text.length <= MAX_CHARS) {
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
                typed = (start + host.clipboard.filter(::typeable)).take(MAX_CHARS)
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

    /** Applies what was typed, clamped to the bounds and put in order; junk leaves the span alone. */
    override fun blur(keep: Boolean) {
        val buffer = typed ?: return
        typed = null
        if (!keep) return
        val (a, b) = RangeSetting.bounds(buffer) ?: return
        setting.value = minOf(a, b)..maxOf(a, b)
    }

    private fun typeable(c: Char) = c.isDigit() || c == '-' || c == ' ' || c == '.' || c == ','

    private companion object {
        /** Horizontal inset of the track: in line with the setting's name and value. */
        const val INSET = RowKit.TEXT_INSET

        /** How much taller a slider row is than a plain one, for its track. */
        const val EXTRA = 4

        /** What the slider needs under its text: a gap and the track with its knobs. */
        const val BLOCK = 7

        /** The track's thickness, as the one-handle slider rows draw theirs. */
        const val THICKNESS = 1.5f

        const val MAX_CHARS = 16
    }
}
