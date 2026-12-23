package dev.delicate.hud

import dev.delicate.DelicateMod
import dev.delicate.config.ConfigManager
import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Module
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.FloatSetting
import dev.delicate.module.setting.IntSetting
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.StringSetting
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.Render2D
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** Panel treatment and text colours shared by every element, owned by the HUD module. */
class HudTheme {
    var background = true
    var backgroundArgb = 0
    var rounding = 4

    /** A line one screen pixel wide around each panel. */
    var outline = true
    var outlineArgb = 0
    var labelArgb = 0
    var valueArgb = 0
    var accentArgb = 0
}

/** One placeable readout on screen. */
abstract class HudPart
@JvmOverloads
constructor(
    private val owner: Module,
    id: String,
    displayName: String,
    anchorH: HudEditor.HAnchor,
    anchorV: HudEditor.VAnchor,
    offsetX: Int,
    offsetY: Int,
    defaultOn: Boolean = true,
) {
    val element: HudEditor.HudElement =
        HudEditor.register(HudEditor.HudElement(id, displayName, anchorH, anchorV, offsetX, offsetY))

    val mc: Minecraft get() = DelicateMod.mc

    /**
     * Added here rather than by a subclass, so that a base-class initialiser puts it in the owner
     * list before any of the part own settings.
     */
    val toggle: BooleanSetting =
        BooleanSetting(displayName, "Show the ${displayName.lowercase()} element", defaultOn)
            .also { owner.settings.add(it) }

    /** Shown: switched on, and its module on too (a plugin's part goes with its module). */
    val on: Boolean get() = toggle.value && owner.enabled

    init {
        // The HUD editor's list switches parts on and off through their toggle.
        element.isShown = { toggle.value && owner.enabled }
        element.setShown = { shown ->
            toggle.value = shown
            if (shown && !owner.enabled) owner.enable()
        }
        toggle.addListener { if (toggle.value && !ConfigManager.applying) element.placeOnShow = true }
    }

    protected val rightAligned get() = element.anchorH == HudEditor.HAnchor.RIGHT

    fun draw(
        context: GuiGraphicsExtractor,
        tr: Font,
        screenW: Int,
        screenH: Int,
        theme: HudTheme,
    ) {
        element.visible = on
        // A hidden part is only sized for the HUD editor, which shows it dimmed.
        if (!on && !HudEditor.editing()) return
        element.w = MIN_W
        element.h = tr.lineHeight + PAD * 2

        measure(tr)

        element.layout(screenW, screenH)
        if (!on) return
        if (element.placeOnShow) HudEditor.findRoom(element, screenW, screenH)

        // Drawn at its natural size and scaled about its top-left corner, so a part needs no idea of its size.
        val scale = element.scale
        if (scale == 1f) {
            paint(context, tr, theme)
            return
        }
        val pose = context.pose()
        pose.pushMatrix()
        try {
            pose.translate(element.x.toFloat(), element.y.toFloat())
            pose.scale(scale, scale)
            pose.translate(-element.x.toFloat(), -element.y.toFloat())
            paint(context, tr, theme)
        } finally {
            pose.popMatrix()
        }
    }

    /** Gathers the data and sizes the element from it. */
    protected abstract fun measure(tr: Font)

    protected abstract fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    )

    // ---- settings ----

    private fun key(
        name: String,
        prefix: Boolean,
    ) = if (prefix) "${element.displayName} $name" else name

    private fun <S : Setting<*>> register(setting: S): S {
        setting.visibleWhen { toggle.value }
        owner.settings.add(setting)
        return setting
    }

    @JvmOverloads
    protected fun bool(
        name: String,
        description: String = "",
        default: Boolean = false,
        prefix: Boolean = true,
    ) = register(BooleanSetting(key(name, prefix), description, default))

    @JvmOverloads
    @JvmName("intSetting")
    protected fun int(
        name: String,
        description: String = "",
        default: Int,
        min: Int,
        max: Int,
        prefix: Boolean = true,
    ) = register(IntSetting(key(name, prefix), description, default, min, max))

    @JvmOverloads
    @JvmName("floatSetting")
    protected fun float(
        name: String,
        description: String = "",
        default: Float,
        min: Float,
        max: Float,
        prefix: Boolean = true,
    ) = register(FloatSetting(key(name, prefix), description, default, min, max))

    @JvmOverloads
    protected fun color(
        name: String,
        description: String = "",
        default: ModColor = ModColor(),
        prefix: Boolean = true,
    ) = register(ColorSetting(key(name, prefix), description, default))

    @JvmOverloads
    protected fun text(
        name: String,
        description: String = "",
        default: String = "",
        maxLength: Int = 128,
        prefix: Boolean = true,
    ) = register(StringSetting(key(name, prefix), description, default, maxLength))

    @JvmOverloads
    @JvmName("enumSetting")
    protected fun enum(
        name: String,
        values: List<String>,
        default: Int = 0,
        description: String = "",
        prefix: Boolean = true,
    ) = register(EnumSetting(key(name, prefix), description, values.toTypedArray(), default))

    // ---- shared drawing ----

    protected fun panel(
        context: GuiGraphicsExtractor,
        theme: HudTheme,
    ) {
        if (!theme.background) return
        val el = element
        if (el.w <= 0 || el.h <= 0) return
        surface(context, theme, el.x, el.y, el.x + el.w, el.y + el.h, theme.rounding.toFloat(), theme.backgroundArgb)
    }

    /** The panel of a part with nothing to show: drawn only in the HUD editor, so it can still be found and moved. */
    protected fun emptyPanel(
        context: GuiGraphicsExtractor,
        theme: HudTheme,
    ) {
        if (HudEditor.editing()) panel(context, theme)
    }

    /** A panel's fill and, with the theme's outline on, its hairline; for panels inside an element too, such as keys. */
    protected fun surface(
        context: GuiGraphicsExtractor,
        theme: HudTheme,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        radius: Float,
        fill: Int,
    ) {
        Render2D.fillRounded(context, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), radius, fill)
        if (theme.outline) Render2D.strokeRounded(context, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), radius, theme.outlineArgb)
    }

    /** A label-and-value list, the shape most readouts take. */
    protected class Rows {
        val labels = ArrayList<String>(8)
        val values = ArrayList<String>(8)
        val labelColors = ArrayList<Int>(8)
        val valueColors = ArrayList<Int>(8)

        val size get() = labels.size

        fun clear() {
            labels.clear()
            values.clear()
            labelColors.clear()
            valueColors.clear()
        }

        /** A colour of 0 means to take the theme colour. */
        fun add(
            label: String,
            value: String,
            labelArgb: Int = 0,
            valueArgb: Int = 0,
        ) {
            labels.add(label)
            values.add(value)
            labelColors.add(labelArgb)
            valueColors.add(valueArgb)
        }
    }

    protected fun measureRows(
        tr: Font,
        rows: Rows,
    ) {
        if (rows.size == 0) {
            element.w = MIN_W
            element.h = tr.lineHeight + PAD * 2
            return
        }

        var widest = 0
        for (i in 0 until rows.size) {
            val rowW = rowWidth(tr, rows, i)
            if (rowW > widest) widest = rowW
        }

        element.w = widest + PAD * 2
        element.h = rows.size * lineHeight(tr) + PAD * 2
    }

    protected fun paintRows(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
        rows: Rows,
    ) {
        if (rows.size == 0) {
            emptyPanel(context, theme)
            return
        }
        panel(context, theme)

        val el = element
        val lineH = lineHeight(tr)

        for (i in 0 until rows.size) {
            val label = rows.labels[i]
            val value = rows.values[i]
            val labelW = tr.fontWidth(label)
            val gap = gapFor(label, value)
            val rowX = if (rightAligned) el.x + el.w - PAD - rowWidth(tr, rows, i) else el.x + PAD
            val rowY = el.y + PAD + i * lineH

            val labelArgb = rows.labelColors[i].let { if (it == 0) theme.labelArgb else it }
            val valueArgb = rows.valueColors[i].let { if (it == 0) theme.valueArgb else it }

            if (label.isNotEmpty()) context.drawFontShadow(tr, label, rowX, rowY, labelArgb)
            if (value.isNotEmpty()) context.drawFontShadow(tr, value, rowX + labelW + gap, rowY, valueArgb)
        }
    }

    private fun rowWidth(
        tr: Font,
        rows: Rows,
        i: Int,
    ): Int {
        val label = rows.labels[i]
        val value = rows.values[i]
        return tr.fontWidth(label) + gapFor(label, value) + tr.fontWidth(value)
    }

    private fun gapFor(
        label: String,
        value: String,
    ) = if (label.isEmpty() || value.isEmpty()) 0 else LABEL_GAP

    protected fun lineHeight(tr: Font) = tr.lineHeight + LINE_GAP

    companion object {
        const val LABEL_GAP = 5
        const val PAD = 4

        /** Space between the rows of a readout, so a column of numbers is not a solid block. */
        const val LINE_GAP = 2
        const val MIN_W = 48
        const val NO_VALUE = "-"

        /** Green through amber to red: the ramp every readout uses for "worse as it rises". */
        fun ramp(fraction: Float): Int {
            val f = fraction.coerceIn(0f, 1f)
            return if (f < 0.5f) {
                val t = f * 2f
                argb(255, (0x55 + (0xFF - 0x55) * t).toInt(), 0xFF, (0x55 * (1f - t)).toInt())
            } else {
                val t = (f - 0.5f) * 2f
                argb(255, 0xFF, (0xFF - (0xFF - 0x55) * t).toInt(), (0x55 * (1f - t)).toInt())
            }
        }

        fun argb(
            a: Int,
            r: Int,
            g: Int,
            b: Int,
        ) = (a shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }
}
