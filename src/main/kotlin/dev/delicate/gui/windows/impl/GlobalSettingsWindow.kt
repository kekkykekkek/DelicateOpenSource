package dev.delicate.gui.windows.impl

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.config.ConfigManager
import dev.delicate.config.GlobalSettings
import dev.delicate.gui.ClickGui
import dev.delicate.gui.GuiTheme
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.ColorPicker
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Themes
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.gui.windows.HitZones
import dev.delicate.gui.windows.WindowBounds
import dev.delicate.gui.windows.WindowKit
import dev.delicate.gui.windows.WindowLayout
import dev.delicate.gui.windows.WindowPage
import dev.delicate.gui.windows.WindowStyle
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.modules.client.Colors
import dev.delicate.module.setting.ModColor
import dev.delicate.render.Render2D
import dev.delicate.ui.licenses.LicensesScreen
import dev.delicate.util.UpdateCheck
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.roundToInt

/** How the client's menus look and behave: fonts and motion on one tab, colours and shapes on the other. */
class GlobalSettingsWindow : WindowPage {
    override val id: String = "global_settings"
    override val order: Int = 30
    override val title = "Settings"
    override val icon = Icons.SETTINGS
    override val minW = 210
    override val minH = 150

    private var tab = 0
    private var tabSlide = 0f
    private var scroll = 0f
    private var contentH = 0
    private var viewH = 0

    private val picker = ColorPicker()
    private val zones = HitZones()
    private val rowZones = ArrayList<Pair<Row, IntArray>>()

    /** The slider being dragged, and where its track lies. */
    private var dragging: Row.Slider? = null
    private var dragTrack = IntArray(2)

    private sealed class Row(
        val label: String,
    ) {
        class Heading(
            label: String,
        ) : Row(label)

        class Toggle(
            label: String,
            val get: () -> Boolean,
            val set: (Boolean) -> Unit,
        ) : Row(label)

        class Choice(
            label: String,
            val options: List<String>,
            val get: () -> Int,
            val set: (Int) -> Unit,
        ) : Row(label)

        class Slider(
            label: String,
            val min: Float,
            val max: Float,
            val get: () -> Float,
            val set: (Float) -> Unit,
            val format: (Float) -> String,
        ) : Row(label)

        class Swatch(
            label: String,
            val color: ModColor,
        ) : Row(label)

        class Action(
            label: String,
            val button: String,
            val icon: Char,
            val run: () -> Unit,
        ) : Row(label)

        class Presets : Row("Presets")
    }

    private val gui: ClickGuiModule? get() = ClickGuiModule.instance
    private val colors: Colors? get() = ModuleManager.get<Colors>()

    private fun dirty() = ConfigManager.markDirty()

    private fun generalRows(): List<Row> = listOf(
        Row.Heading("Text"),
        Row.Choice("Font", GlobalSettings.FontChoice.entries.map { it.display }, { GlobalSettings.font.ordinal }) {
            GlobalSettings.font = GlobalSettings.FontChoice.entries[it]
        },
        Row.Choice("Shadow", GlobalSettings.TextShadow.entries.map { it.display }, { GlobalSettings.textShadow.ordinal }) {
            GlobalSettings.textShadow = GlobalSettings.TextShadow.entries[it]
        },
        Row.Toggle("Font Everywhere", { GlobalSettings.fontEverywhere }) {
            GlobalSettings.fontEverywhere = it
        },
        Row.Heading("Motion"),
        Row.Choice("Easing", GlobalSettings.AnimationCurve.entries.map { it.display }, { GlobalSettings.animations.ordinal }) {
            GlobalSettings.animations = GlobalSettings.AnimationCurve.entries[it]
        },
        Row.Toggle("Open Animation", { gui?.openAnimation?.value != false }) {
            gui?.openAnimation?.value = it
        },
        Row.Heading("Layout"),
        Row.Choice("Tab Bar", GlobalSettings.Sidebar.entries.map { it.display }, { GlobalSettings.sidebar.ordinal }) {
            GlobalSettings.sidebar = GlobalSettings.Sidebar.entries[it]
        },
        Row.Toggle("Fit To Screen", { gui?.autoFit?.value != false }) {
            gui?.autoFit?.value = it
        },
        Row.Toggle("Tooltips", { gui?.tooltips?.value != false }) {
            gui?.tooltips?.value = it
        },
        Row.Action("Column Sizes", "Reset", Icons.RESET) {
            ClickGui.resetColumnSizes()
            dirty()
        },
        Row.Action("Window Layout", "Reset", Icons.RESET) {
            WindowLayout.reset()
            dirty()
        },
        Row.Heading("Menu"),
        Row.Toggle("Blur", { GlobalSettings.blur }) {
            GlobalSettings.blur = it
        },
        Row.Choice("Intro", GlobalSettings.IntroStyle.entries.map { it.display }, { GlobalSettings.intro.ordinal }) {
            GlobalSettings.intro = GlobalSettings.IntroStyle.entries[it]
        },
        Row.Toggle("Intro Sound", { GlobalSettings.introSound }) {
            GlobalSettings.introSound = it
        },
        Row.Toggle("Update Notice", { GlobalSettings.updateNotice }) {
            GlobalSettings.updateNotice = it
            UpdateCheck.start()
        },
        Row.Toggle("Smooth Corners", { GlobalSettings.smoothCorners }) {
            GlobalSettings.smoothCorners = it
        },
        Row.Heading("About"),
        Row.Action("Licenses", "View", Icons.INFO) {
            val mc = Minecraft.getInstance()
            mc.setScreenAndShow(LicensesScreen(mc.gui.screen()))
        },
    )

    /** While the Colors module themes the GUI it sets the accent family, so only background and text are picked here. */
    private fun themeRows(): List<Row> {
        val themed = GuiTheme.themed
        val rows = mutableListOf<Row>(Row.Presets())
        rows += Row.Heading("Colours")
        rows += Row.Toggle("From Colors Module", { GuiTheme.themed }) { setThemed(it) }
        if (!themed) {
            rows += Row.Swatch("Accent", GlobalSettings.accentColor)
            rows += Row.Swatch("Header", GlobalSettings.headerColor)
        } else {
            colors?.let { rows += Row.Swatch("Accent", it.primary.custom) }
        }
        rows += Row.Swatch("Background", GlobalSettings.backgroundColor)
        rows += Row.Swatch("Text", GlobalSettings.textColor)
        if (!themed) {
            rows += Row.Swatch("Border", GlobalSettings.borderColor)
            rows += Row.Swatch("Hover", GlobalSettings.hoverColor)
            rows += Row.Swatch("Enabled", GlobalSettings.enabledColor)
        }
        rows += Row.Heading("Shape")
        rows += Row.Slider("Panel Opacity", 96f, 255f, { GlobalSettings.backgroundColor.a.toFloat() }, {
            GlobalSettings.backgroundColor.a = it.roundToInt()
        }) { "${(it / 255f * 100).roundToInt()}%" }
        rows += Row.Slider("Corner Radius", 0f, 12f, { (gui?.rounding?.value ?: 4).toFloat() }, {
            gui?.rounding?.value = it.roundToInt()
        }) { "${it.roundToInt()}" }
        rows += Row.Choice("ClickGUI Look", listOf(ClickGuiModule.STYLE_CLASSIC, ClickGuiModule.STYLE_MODERN), { if (gui?.classic == false) 1 else 0 }) {
            gui?.style?.value = it
        }
        if (gui?.classic == false) {
            rows += Row.Choice("Headers", listOf(ClickGuiModule.HEADER_MINIMAL, ClickGuiModule.HEADER_ACCENT), { if (gui?.accentHeaders == true) 1 else 0 }) {
                gui?.header?.value = gui?.header?.values?.indexOf(if (it == 1) ClickGuiModule.HEADER_ACCENT else ClickGuiModule.HEADER_MINIMAL)?.coerceAtLeast(0) ?: 0
            }
            rows += Row.Toggle("Icons", { gui?.icons?.value != false }) {
                gui?.icons?.value = it
            }
        }
        rows += Row.Slider("Background Dim", 0f, 255f, { (gui?.dim?.value ?: 144).toFloat() }, {
            gui?.dim?.value = it.roundToInt()
        }) { "${(it / 255f * 100).roundToInt()}%" }
        return rows
    }

    private fun setThemed(on: Boolean) {
        val colors = colors ?: return
        colors.themeGui.value = on
        // A picker left open on a colour the palette now sets would edit nothing visible.
        picker.close()
        dirty()
    }

    private fun activeRows(): List<Row> = if (tab == 0) generalRows() else themeRows()

    override fun render(
        context: GuiGraphicsExtractor,
        tr: Font,
        bounds: WindowBounds,
        mouseX: Int,
        mouseY: Int,
    ) {
        zones.clear()
        rowZones.clear()
        val pad = WindowStyle.PAD
        val left = bounds.x + pad
        val right = bounds.right - pad

        // General and Theme.
        val tabsY = bounds.y + pad
        val tabsH = 18
        val labels = listOf("General", "Theme")
        tabSlide = Anim.value(id to "tabs", tab.toFloat(), Anim.FAST)
        val hoveredTab = if (mouseY >= tabsY && mouseY < tabsY + tabsH) Widgets.segmentAt(left, right - left, labels.size, mouseX.toDouble()) else -1
        Widgets.segmented(context, tr, left, tabsY, right - left, tabsH, labels, tabSlide, hoveredTab, tab)
        zones.add("tabs", left, tabsY, right - left, tabsH)
        if (hoveredTab >= 0 && hoveredTab != tab) context.requestCursor(Cursors.HAND)

        val top = tabsY + tabsH + 6
        val bottom = bounds.bottom - 4
        viewH = (bottom - top).coerceAtLeast(0)
        val rows = activeRows()
        contentH = rows.sumOf { heightOf(it, tr, right - left) }
        scroll = scroll.coerceIn(0f, (contentH - viewH).coerceAtLeast(0).toFloat())

        Render2D.pushScissor(context, bounds.x, top, bounds.right, bottom)
        var y = top - scroll.roundToInt()
        val inView = mouseY >= top && mouseY < bottom
        for (row in rows) {
            val h = heightOf(row, tr, right - left)
            if (y + h > top && y < bottom) drawRow(context, tr, row, left, y, right - left, h, if (inView) mouseX else -1, if (inView) mouseY else -1)
            rowZones.add(row to intArrayOf(left, y, right - left, h))
            y += h
        }
        Render2D.popScissor(context)
        Widgets.scrollbar(context, bounds.right - 4f, top.toFloat(), bottom.toFloat(), contentH.toFloat(), viewH.toFloat(), scroll, 1f)

        // The colour picker floats over the rows, under the swatch that opened it where there is room.
        if (picker.isOpen) {
            val pw = (right - left).coerceAtMost(200)
            val anchor = rowZones.firstOrNull { (r, _) -> r is Row.Swatch && r.color === picker.target }?.second
            var py = anchor?.let { it[1] + it[3] + 2 } ?: (bottom - ColorPicker.HEIGHT)
            if (py + ColorPicker.HEIGHT > bounds.bottom - 4) py = ((anchor?.get(1) ?: bottom) - ColorPicker.HEIGHT - 2)
            py = py.coerceIn(bounds.y, (bounds.bottom - ColorPicker.HEIGHT).coerceAtLeast(bounds.y))
            picker.draw(context, tr, right - pw, py, pw, mouseX, mouseY)
        }
    }

    private fun heightOf(
        row: Row,
        tr: Font,
        w: Int,
    ): Int = when (row) {
        is Row.Heading -> 18
        is Row.Presets -> presetRows(tr, w) * (PRESET_H + 4) + 2
        else -> ROW_H
    }

    private fun presetLayout(
        tr: Font,
        w: Int,
    ): List<IntArray> {
        // Chips flow left to right and wrap: x, y, width for each preset.
        val out = ArrayList<IntArray>()
        var x = 0
        var y = 0
        for (p in Themes.presets) {
            val cw = tr.fontWidth(p.name) + 22
            if (x > 0 && x + cw > w) {
                x = 0
                y += PRESET_H + 4
            }
            out.add(intArrayOf(x, y, cw))
            x += cw + 4
        }
        return out
    }

    private fun presetRows(
        tr: Font,
        w: Int,
    ): Int = (presetLayout(tr, w).maxOfOrNull { it[1] } ?: 0) / (PRESET_H + 4) + 1

    private fun drawRow(
        context: GuiGraphicsExtractor,
        tr: Font,
        row: Row,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mouseX: Int,
        mouseY: Int,
    ) {
        val textY = y + (h - tr.lineHeight) / 2
        val hovered = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h
        when (row) {
            is Row.Heading -> {
                context.drawFontShadow(tr, row.label, x, y + 7, Ui.textTertiary)
                Widgets.separator(context, x + tr.fontWidth(row.label) + 6, x + w, y + 11)
            }

            is Row.Presets -> {
                val current = Themes.current()
                presetLayout(tr, w).forEachIndexed { i, (px, py, pw) ->
                    val p = Themes.presets[i]
                    val cx = x + px
                    val cy = y + 2 + py
                    val hot = mouseX >= cx && mouseX < cx + pw && mouseY >= cy && mouseY < cy + PRESET_H
                    val hover = Anim.bool(id to "preset:${p.name}", hot, Anim.FAST)
                    val chosen = p === current
                    val fill = Ui.mix(Ui.alpha(Ui.text, 0x0E), Ui.alpha(Ui.text, 0x1C), hover)
                    Render2D.fillRounded(context, cx.toFloat(), cy.toFloat(), (cx + pw).toFloat(), (cy + PRESET_H).toFloat(), PRESET_H / 2f, if (chosen) Ui.accentSoft else fill)
                    if (chosen) Render2D.strokeRounded(context, cx.toFloat(), cy.toFloat(), (cx + pw).toFloat(), (cy + PRESET_H).toFloat(), PRESET_H / 2f, Ui.accent)
                    // The preset's own background with its accent as a dot on it.
                    Render2D.disc(context, cx + 8f, cy + PRESET_H / 2f, 9f, (0xFF shl 24) or p.background)
                    Render2D.disc(context, cx + 8f, cy + PRESET_H / 2f, 5f, (0xFF shl 24) or p.accent)
                    Render2D.ring(context, cx + 8f, cy + PRESET_H / 2f, 9f, Ui.alpha(Ui.text, 0x40))
                    context.drawFontShadow(tr, p.name, cx + 16, cy + (PRESET_H - tr.lineHeight) / 2, if (chosen || hot) Ui.textPrimary else Ui.textSecondary)
                    zones.add("preset:$i", cx, cy, pw, PRESET_H)
                    if (hot) context.requestCursor(Cursors.HAND)
                }
            }

            is Row.Toggle -> {
                label(context, tr, row.label, x, textY, hovered)
                val on = Anim.bool(id to "toggle:${row.label}", row.get(), Anim.NORMAL)
                Widgets.switch(context, x + w - 17, y + (h - 10) / 2, 17, 10, on, if (hovered) 1f else 0f)
                if (hovered) context.requestCursor(Cursors.HAND)
            }

            is Row.Choice -> {
                val labelW = tr.fontWidth(row.label)
                val room = w - labelW - 12
                val segW = row.options.maxOf { tr.fontWidth(it) } + 12
                label(context, tr, row.label, x, textY, hovered)
                if (row.options.size <= 3 && segW * row.options.size <= room) {
                    val sw = segW * row.options.size
                    val sx = x + w - sw
                    val slide = Anim.value(id to "choice:${row.label}", row.get().toFloat(), Anim.FAST)
                    val hov = if (hovered) Widgets.segmentAt(sx, sw, row.options.size, mouseX.toDouble()) else -1
                    Widgets.segmented(context, tr, sx, y + (h - 16) / 2, sw, 16, row.options, slide, hov, row.get())
                    zones.add("choice:${row.label}", sx, y, sw, h)
                } else {
                    // Too many to show at once: the current one between arrows that step through them.
                    val value = row.options[row.get().coerceIn(0, row.options.size - 1)]
                    val vw = tr.fontWidth(value)
                    val rightX = x + w
                    Icons.draw(context, tr, Icons.CHEVRON_RIGHT, rightX - Icons.SIZE, y + (h - Icons.SIZE) / 2, if (hovered) Ui.accent else Ui.textTertiary)
                    context.drawFontShadow(tr, value, rightX - Icons.SIZE - 3 - vw, textY, Ui.accent)
                    val prevX = rightX - Icons.SIZE - 6 - vw - Icons.SIZE
                    Icons.draw(context, tr, Icons.CHEVRON_LEFT, prevX, y + (h - Icons.SIZE) / 2, if (hovered) Ui.accent else Ui.textTertiary)
                    zones.add("prev:${row.label}", prevX - 3, y, Icons.SIZE + 6, h)
                }
                if (hovered) context.requestCursor(Cursors.HAND)
            }

            is Row.Slider -> {
                label(context, tr, row.label, x, textY, hovered)
                val trackW = (w * 0.42f).roundToInt().coerceIn(50, 120)
                val tx1 = x + w - trackW
                val value = row.get()
                val text = row.format(value)
                context.drawFontShadow(tr, text, tx1 - 8 - tr.fontWidth(text), textY, if (hovered || dragging?.label == row.label) Ui.textPrimary else Ui.textSecondary)
                val f = ((value - row.min) / (row.max - row.min)).coerceIn(0f, 1f)
                Widgets.slider(context, tx1 + 3f, y + h / 2f, (x + w - 3).toFloat(), f, if (hovered || dragging?.label == row.label) 1f else 0f)
                zones.add("slider:${row.label}", tx1, y, trackW, h)
                if (hovered) context.requestCursor(Cursors.HAND)
            }

            is Row.Swatch -> {
                label(context, tr, row.label, x, textY, hovered)
                val open = picker.target === row.color
                val sx = x + w - 26
                Widgets.swatch(context, sx, y + (h - 12) / 2, 26, 12, row.color.argb)
                if (open) Render2D.strokeRounded(context, sx - 1.5f, y + (h - 12) / 2 - 1.5f, sx + 27.5f, y + (h + 12) / 2 + 1.5f, Ui.controlRadius + 1.5f, Ui.accent)
                val hex = "#%02X%02X%02X".format(row.color.r, row.color.g, row.color.b)
                context.drawFontShadow(tr, hex, sx - 6 - tr.fontWidth(hex), textY, Ui.textTertiary)
                if (hovered) context.requestCursor(Cursors.HAND)
            }

            is Row.Action -> {
                label(context, tr, row.label, x, textY, hovered)
                val bw = Widgets.buttonWidth(tr, row.button, row.icon)
                WindowKit.button(context, tr, zones, id, "action:${row.label}", x + w - bw, y + (h - WindowStyle.BTN_H) / 2, row.button, row.icon, mouseX, mouseY)
            }
        }
    }

    private fun label(
        context: GuiGraphicsExtractor,
        tr: Font,
        text: String,
        x: Int,
        y: Int,
        hovered: Boolean,
    ) {
        context.drawFontShadow(tr, text, x, y, if (hovered) Ui.textPrimary else Ui.mix(Ui.textPrimary, Ui.textSecondary, 0.35f))
    }

    override fun mouseClicked(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean {
        if (picker.mouseClicked(mouseX, mouseY)) return true

        if (zones.hit("tabs", mouseX, mouseY)) {
            val z = zones["tabs"]!!
            val picked = Widgets.segmentAt(z[0], z[2], 2, mouseX)
            if (picked >= 0 && picked != tab) {
                tab = picked
                scroll = 0f
                picker.close()
            }
            return true
        }

        zones.at(mouseX, mouseY)?.let { name ->
            when {
                name.startsWith("preset:") -> {
                    Themes.apply(Themes.presets[name.removePrefix("preset:").toInt()])
                    picker.close()
                    return true
                }

                name.startsWith("action:") -> {
                    val label = name.removePrefix("action:")
                    (rowZones.firstOrNull { it.first.label == label }?.first as? Row.Action)?.run?.invoke()
                    return true
                }
            }
        }

        val (row, z) = rowZones.firstOrNull { (_, z) -> HitZones.inside(z, mouseX, mouseY) } ?: return bounds.contains(mouseX, mouseY)
        when (row) {
            is Row.Toggle -> row.set(!row.get())

            is Row.Choice -> {
                val seg = zones["choice:${row.label}"]
                if (seg != null && HitZones.inside(seg, mouseX, mouseY)) {
                    val i = Widgets.segmentAt(seg[0], seg[2], row.options.size, mouseX)
                    if (i >= 0) row.set(i)
                } else {
                    // A click steps on; the left arrow, or the right button, steps back.
                    val n = row.options.size
                    val back = button == InputConstants.MOUSE_BUTTON_RIGHT || zones.hit("prev:${row.label}", mouseX, mouseY)
                    row.set((row.get() + if (back) n - 1 else 1) % n)
                }
            }

            is Row.Slider -> {
                val track = zones["slider:${row.label}"]
                if (track != null && HitZones.inside(track, mouseX, mouseY)) {
                    dragging = row
                    dragTrack = intArrayOf(track[0] + 3, track[2] - 6)
                    slide(mouseX)
                }
            }

            is Row.Swatch -> if (picker.target === row.color) picker.close() else picker.open(row.color, row.label)

            else -> {}
        }
        return true
    }

    private fun slide(mouseX: Double) {
        val row = dragging ?: return
        val f = ((mouseX - dragTrack[0]) / dragTrack[1].coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
        row.set(row.min + (row.max - row.min) * f)
    }

    override fun mouseDragged(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean {
        if (picker.mouseDragged(mouseX, mouseY)) return true
        if (dragging == null) return false
        slide(mouseX)
        return true
    }

    override fun mouseReleased(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean {
        val picked = picker.mouseReleased()
        if (dragging != null) {
            dragging = null
            dirty()
            return true
        }
        return picked
    }

    override fun mouseScrolled(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        horizontal: Double,
        vertical: Double,
    ): Boolean {
        if (contentH <= viewH) return false
        scroll = (scroll - vertical.toFloat() * SCROLL_STEP).coerceIn(0f, (contentH - viewH).toFloat())
        return true
    }

    override fun blur() {
        picker.close()
    }

    private companion object {
        const val ROW_H = 20
        const val PRESET_H = 15
        const val SCROLL_STEP = 16f
    }
}
