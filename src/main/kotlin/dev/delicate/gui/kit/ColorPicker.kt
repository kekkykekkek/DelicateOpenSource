package dev.delicate.gui.kit

import dev.delicate.config.ConfigManager
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.drawFontShadowMono
import dev.delicate.gui.font.monoWidth
import dev.delicate.module.setting.ModColor
import dev.delicate.render.ColorMath
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * A colour picker for one [ModColor]: saturation/brightness square, hue strip, alpha strip and hex field. Edits the
 * colour in place.
 */
class ColorPicker {
    var target: ModColor? = null
        private set
    var label = ""
        private set

    private var hue = 0f
    private var mode = NONE
    private var sv = IntArray(4)
    private var hueArea = IntArray(4)
    private var alphaArea = IntArray(4)
    private var closeArea = IntArray(4)
    private var box = IntArray(4)

    val isOpen: Boolean get() = target != null

    fun open(
        color: ModColor,
        name: String,
    ) {
        target = color
        label = name
        hue = ColorMath.rgbToHsv(color.r, color.g, color.b)[0]
    }

    fun close() {
        target = null
        mode = NONE
    }

    /** Draws the picker [w] wide with its top-left at ([x], [y]). */
    fun draw(
        context: GuiGraphicsExtractor,
        tr: Font,
        x: Int,
        y: Int,
        w: Int,
        mouseX: Int,
        mouseY: Int,
    ) {
        val c = target ?: return
        val r = Ui.controlRadius
        box = intArrayOf(x, y, w, HEIGHT)
        Render2D.batch {
            Render2D.softShadow(context, x.toFloat(), y + 2f, (x + w).toFloat(), (y + HEIGHT + 2).toFloat(), Ui.radius.toFloat(), 10f, Ui.shadow)
            Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + HEIGHT).toFloat(), Ui.radius.toFloat(), Ui.surfaceOverlay)
        }
        Render2D.strokeRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + HEIGHT).toFloat(), Ui.radius.toFloat(), Ui.outline)

        val pad = 7
        val left = x + pad
        val right = x + w - pad
        val iw = right - left
        context.drawFontShadow(tr, label, left, y + 6, Ui.textPrimary)
        val closeSize = 13
        closeArea = intArrayOf(right - closeSize, y + 3, closeSize, closeSize)
        val closeHot = mouseX >= closeArea[0] && mouseX < closeArea[0] + closeSize && mouseY >= closeArea[1] && mouseY < closeArea[1] + closeSize
        Widgets.iconButton(context, tr, closeArea[0], closeArea[1], closeSize, Icons.CLOSE, if (closeHot) 1f else 0f)
        if (closeHot) context.requestCursor(Cursors.HAND)

        var cy = y + 20
        sv = intArrayOf(left, cy, iw, SV_H)
        val hueRgb = (0xFF shl 24) or ColorMath.hsvToRgb(hue, 1f, 1f)
        Render2D.fillRoundedH(context, left.toFloat(), cy.toFloat(), right.toFloat(), (cy + SV_H).toFloat(), r, 0xFFFFFFFF.toInt(), hueRgb)
        Render2D.fillRounded(context, left.toFloat(), cy.toFloat(), right.toFloat(), (cy + SV_H).toFloat(), r, 0, 0xFF000000.toInt())
        Render2D.strokeRounded(context, left.toFloat(), cy.toFloat(), right.toFloat(), (cy + SV_H).toFloat(), r, Ui.alpha(Ui.text, 0x30))
        val hsv = ColorMath.rgbToHsv(c.r, c.g, c.b)
        marker(context, left + hsv[1] * iw, cy + (1f - hsv[2]) * SV_H, c.argb(255))
        cy += SV_H + 8

        val stripH = 6
        hueArea = intArrayOf(left, cy - 3, iw, stripH + 6)
        val stops = 6
        for (seg in 0 until stops) {
            val sx1 = left + iw.toFloat() * seg / stops
            val sx2 = left + iw.toFloat() * (seg + 1) / stops
            val c1 = (0xFF shl 24) or ColorMath.hsvToRgb(seg.toFloat() / stops, 1f, 1f)
            val c2 = (0xFF shl 24) or ColorMath.hsvToRgb((seg + 1).toFloat() / stops % 1f, 1f, 1f)
            val ends =
                when (seg) {
                    0 -> Render2D.CORNERS_LEFT
                    stops - 1 -> Render2D.CORNERS_RIGHT
                    else -> Render2D.CORNERS_NONE
                }
            Render2D.fillRoundedH(context, sx1, cy.toFloat(), sx2, (cy + stripH).toFloat(), stripH / 2f, c1, if (seg == stops - 1) (0xFF shl 24) or ColorMath.hsvToRgb(0.9999f, 1f, 1f) else c2, ends)
        }
        marker(context, left + hue * iw, cy + stripH / 2f, hueRgb)
        cy += stripH + 10

        alphaArea = intArrayOf(left, cy - 3, iw, stripH + 6)
        val rgb = c.rgb
        Widgets.swatch(context, left, cy, iw, stripH, rgb, stripH / 2f)
        Render2D.fillRoundedH(context, left.toFloat(), cy.toFloat(), right.toFloat(), (cy + stripH).toFloat(), stripH / 2f, rgb, (0xFF shl 24) or rgb)
        marker(context, left + c.a / 255f * iw, cy + stripH / 2f, (0xFF shl 24) or rgb)
        cy += stripH + 9

        // The colour as hex, with a sample of it.
        val hex = if (c.a == 0xFF) "#%02X%02X%02X".format(c.r, c.g, c.b) else "#%02X%02X%02X%02X".format(c.r, c.g, c.b, c.a)
        Widgets.swatch(context, left, cy, 14, 10, c.argb)
        context.drawFontShadowMono(tr, hex, left + 20, cy + 1, Ui.textSecondary)
        val alphaText = "${(c.a * 100 / 255)}%"
        context.drawFontShadowMono(tr, alphaText, right - tr.monoWidth(alphaText), cy + 1, Ui.textTertiary)
    }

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

    /** True when the press landed on the picker; a press outside it closes it and is left for the caller. */
    fun mouseClicked(
        mx: Double,
        my: Double,
    ): Boolean {
        if (target == null) return false
        when {
            inside(closeArea, mx, my) -> close()

            inside(sv, mx, my) -> mode = SV

            inside(hueArea, mx, my) -> mode = HUE

            inside(alphaArea, mx, my) -> mode = ALPHA

            inside(box, mx, my) -> return true

            else -> {
                close()
                return false
            }
        }
        apply(mx, my)
        return true
    }

    fun mouseDragged(
        mx: Double,
        my: Double,
    ): Boolean {
        if (mode == NONE) return false
        apply(mx, my)
        return true
    }

    fun mouseReleased(): Boolean {
        if (mode == NONE) return false
        mode = NONE
        ConfigManager.markDirty()
        return true
    }

    private fun apply(
        mx: Double,
        my: Double,
    ) {
        val c = target ?: return
        when (mode) {
            SV -> {
                val s = ((mx - sv[0]) / sv[2]).toFloat().coerceIn(0f, 1f)
                val v = (1f - (my - sv[1]) / sv[3]).toFloat().coerceIn(0f, 1f)
                set(c, ColorMath.hsvToRgb(hue, s, v))
            }

            HUE -> {
                hue = ((mx - hueArea[0]) / hueArea[2]).toFloat().coerceIn(0f, 0.9999f)
                val hsv = ColorMath.rgbToHsv(c.r, c.g, c.b)
                set(c, ColorMath.hsvToRgb(hue, hsv[1], hsv[2]))
            }

            ALPHA -> c.a = (((mx - alphaArea[0]) / alphaArea[2]) * 255).toInt().coerceIn(0, 255)
        }
    }

    private fun set(
        c: ModColor,
        rgb: Int,
    ) {
        c.r = (rgb shr 16) and 0xFF
        c.g = (rgb shr 8) and 0xFF
        c.b = rgb and 0xFF
    }

    private fun inside(
        z: IntArray,
        mx: Double,
        my: Double,
    ) = mx >= z[0] && mx < z[0] + z[2] && my >= z[1] && my < z[1] + z[3]

    companion object {
        const val SV_H = 70
        const val HEIGHT = 20 + SV_H + 8 + 6 + 10 + 6 + 9 + 10 + 7

        private const val NONE = -1
        private const val SV = 0
        private const val HUE = 1
        private const val ALPHA = 2
    }
}
