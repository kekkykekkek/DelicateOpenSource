package dev.delicate.gui.settings

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.gui.Panel
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.Binds
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.KeybindSetting
import dev.delicate.module.setting.StringSetting
import dev.delicate.render.Render2D
import dev.delicate.util.input.Keys
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.KeyEvent
import kotlin.math.roundToInt
import kotlin.math.sin

/** A switch. */
internal class ToggleRow(
    setting: BooleanSetting,
) : SettingRow<BooleanSetting>(setting) {
    private var on = Float.NaN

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
        val toggleH = (h - 7).coerceIn(TOGGLE_MIN_H, TOGGLE_MAX_H)
        val toggleW = (toggleH * 1.75f).roundToInt()
        val toggleX = x + w - toggleW - RowKit.RIGHT_INSET
        val toggleY = y + (h - toggleH) / 2
        RowKit.drawName(context, tr, setting.name, x, y + (h - tr.lineHeight) / 2, toggleX - RowKit.VALUE_GAP, hover, host.highlighted(setting))
        on = ease(host, on, if (setting.value) 1f else 0f)
        Widgets.switch(context, toggleX, toggleY, toggleW, toggleH, on, hover)
    }

    override fun click(
        host: RowHost,
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        button: Int,
    ) = setting.toggle()

    override fun settle() {
        super.settle()
        on = Float.NaN
    }

    private companion object {
        const val TOGGLE_MIN_H = 8
        const val TOGGLE_MAX_H = 12
    }
}

/** A key or mouse bind: a chip with the bind, which listens for the next key when clicked. */
internal class BindRow(
    setting: KeybindSetting,
) : SettingRow<KeybindSetting>(setting) {
    /** A modifier pressed while listening: a combo's start, bound alone only if it comes back up first. */
    private var pendingModifier = Keys.UNKNOWN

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
        val listening = host.focused === this
        val value =
            when {
                listening && pendingModifier != Keys.UNKNOWN -> Binds.label(Binds.key(pendingModifier)) + "+…"
                listening -> "Press a key…"
                setting.isBound -> Binds.label(setting.value)
                else -> "None"
            }
        val chipH = tr.lineHeight + 3
        val chipW = Widgets.chipWidth(tr, value)
        val chipX = x + w - RowKit.RIGHT_INSET - chipW
        RowKit.drawName(context, tr, setting.name, x, y + (h - tr.lineHeight) / 2, chipX - RowKit.VALUE_GAP, hover, host.highlighted(setting))
        val ink =
            when {
                listening -> Ui.accent
                !setting.isBound -> RowKit.textDim
                ModuleManager.bindClashes(setting.value, setting).isNotEmpty() -> Ui.warning
                else -> Ui.textPrimary
            }
        val fill = if (listening) Ui.accentSoft else Ui.alpha(Ui.text, 0x14)
        Widgets.chip(context, tr, chipX, y + (h - chipH) / 2, chipH, value, ink, fill)
        if (listening) {
            val pulse = 0.55f + 0.45f * sin(System.currentTimeMillis() / 160.0).toFloat()
            Render2D.strokeRounded(context, chipX.toFloat(), y + (h - chipH) / 2f, (chipX + chipW).toFloat(), y + (h + chipH) / 2f, minOf(Ui.controlRadius, chipH / 2f), Ui.fade(Ui.accent, pulse))
        }
    }

    /** Left listens for a key, right clears, middle switches between toggle and hold. */
    override fun click(
        host: RowHost,
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        button: Int,
    ) {
        when (button) {
            InputConstants.MOUSE_BUTTON_RIGHT -> setting.clear()

            InputConstants.MOUSE_BUTTON_MIDDLE -> if (setting.combos && setting.isBound) setting.value = Binds.withHold(setting.value, !Binds.isHold(setting.value))

            else -> {
                host.focus(this)
                pendingModifier = Keys.UNKNOWN
            }
        }
    }

    /** While listening, middle and side buttons become the bind, and right-click clears it. */
    override fun focusedMouse(
        host: RowHost,
        button: Int,
        modifiers: Int,
    ): Boolean {
        if (button == InputConstants.MOUSE_BUTTON_LEFT) return false
        host.focus(null)
        if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
            setting.clear()
        } else {
            setting.value = Binds.withHold(Binds.mouse(Binds.mouseFromSdl(button), if (setting.combos) Binds.comboMods(modifiers) else 0), Binds.isHold(setting.value))
        }
        return true
    }

    override fun keyPressed(
        host: RowHost,
        input: KeyEvent,
    ) {
        // A modifier may start a combo, so it waits: the next key completes it, or it is bound alone when let go.
        if (setting.combos && Binds.isModifierKey(input.key)) {
            pendingModifier = input.key
            return
        }
        host.focus(null)
        when (input.key) {
            InputConstants.KEY_ESCAPE, Keys.UNKNOWN -> {}

            InputConstants.KEY_DELETE, InputConstants.KEY_BACKSPACE -> setting.clear()

            else -> {
                setting.value = Binds.withHold(Binds.key(input.key, if (setting.combos) Binds.comboMods(input.modifiers()) else 0), Binds.isHold(setting.value))
                host.keyBound(input.key)
            }
        }
    }

    override fun keyReleased(
        host: RowHost,
        input: KeyEvent,
    ): Boolean {
        if (input.key != pendingModifier) return false
        setting.value = Binds.withHold(Binds.key(input.key), Binds.isHold(setting.value))
        host.keyBound(input.key)
        host.focus(null)
        return true
    }

    override fun blur(keep: Boolean) {
        pendingModifier = Keys.UNKNOWN
    }
}

/** An option list, or a module's Page selector: the page's name between arrows, with a dot for each page under it. */
internal class ChoiceRow(
    setting: EnumSetting,
) : SettingRow<EnumSetting>(setting) {
    /** "Page" selectors split a module's settings into groups. */
    private val isPage get() = setting.name == "Page" && setting.values.size > 1

    override fun height(host: RowHost): Int = if (isPage) maxOf(Panel.SETTING_HEIGHT, host.font.lineHeight + 7) else Panel.SETTING_HEIGHT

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
        if (isPage) drawPage(host, context, x, y, w, h, mx, my) else drawOptions(host, context, x, y, w, h)
    }

    private fun drawPage(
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
        val hovered = mx >= x && mx < x + w && my >= y && my < y + h
        val left = hovered && mx < x + w / 2
        val label = setting.current
        val labelW = tr.fontWidth(label)
        val cy = y + (h - tr.lineHeight) / 2 - 1
        context.drawFontShadow(tr, label, x + (w - labelW) / 2, cy, Ui.textPrimary)
        val arrowY = y + (h - Icons.SIZE) / 2 - 1
        Icons.draw(context, tr, Icons.CHEVRON_LEFT, x + RowKit.TEXT_INSET - 2, arrowY, if (hovered && left) Ui.accent else RowKit.textDim)
        Icons.draw(context, tr, Icons.CHEVRON_RIGHT, x + w - RowKit.RIGHT_INSET - Icons.SIZE + 1, arrowY, if (hovered && !left) Ui.accent else RowKit.textDim)

        val count = setting.values.size
        val gap = 4f
        val dot = 2f
        val total = count * dot + (count - 1) * gap
        var dx = x + (w - total) / 2f
        val dy = (y + h - 2.5f)
        for (i in 0 until count) {
            val on = i == setting.value
            Render2D.disc(context, dx + dot / 2f, dy, if (on) dot + 0.6f else dot, if (on) Ui.accent else Ui.alpha(Ui.text, 0x38))
            dx += dot + gap
        }
        if (hovered) context.requestCursor(Cursors.HAND)
    }

    /** Its name, then the current choice in the accent with an arrow to step on. */
    private fun drawOptions(
        host: RowHost,
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
    ) {
        val tr = host.font
        val textY = y + (h - tr.lineHeight) / 2
        val arrowX = x + w - RowKit.RIGHT_INSET - Icons.SIZE + 2
        val shown = Widgets.fitHead(tr, setting.current, (w * RowKit.VALUE_MAX_SHARE).toInt())
        // The arrow is a hint; in a narrow column it gives its room to the name.
        val withArrow = x + RowKit.TEXT_INSET + tr.fontWidth(setting.name) + RowKit.VALUE_GAP + tr.fontWidth(shown) <= arrowX - 1
        val valueRight = if (withArrow) arrowX - 1 else x + w - RowKit.RIGHT_INSET
        val valueX = valueRight - tr.fontWidth(shown)
        RowKit.drawName(context, tr, setting.name, x, textY, valueX - RowKit.VALUE_GAP, hover, host.highlighted(setting))
        context.drawFontShadow(tr, shown, valueX, textY, Ui.mix(Ui.accent, Ui.accentHover, hover))
        if (withArrow) Icons.draw(context, tr, Icons.CHEVRON_RIGHT, arrowX, y + (h - Icons.SIZE) / 2, Ui.fade(Ui.accent, 0.5f + 0.5f * hover))
    }

    /** Left steps on, right steps back; a page selector steps by the side of it clicked. */
    override fun click(
        host: RowHost,
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        button: Int,
    ) {
        val back = if (isPage) mx < x + w / 2.0 else button == InputConstants.MOUSE_BUTTON_RIGHT
        val n = setting.values.size
        if (back) setting.value = (setting.value - 1 + n) % n else setting.next()
    }
}

/** A line of text, typed into inline; edits apply live and Escape puts the old text back. */
internal class TextRow(
    setting: StringSetting,
) : SettingRow<StringSetting>(setting) {
    private var original = ""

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
        val textY = y + (h - tr.lineHeight) / 2
        val boxRight = x + w - RowKit.RIGHT_INSET + 2
        val nameRight = RowKit.drawName(context, tr, setting.name, x, textY, x + w / 2 - RowKit.VALUE_GAP, hover, host.highlighted(setting))
        val boxLeft = maxOf(nameRight + RowKit.VALUE_GAP, x + w / 3)
        val fieldHovered = mx >= boxLeft && mx < boxRight && my >= y + 2 && my < y + h - 2
        val editing = host.focused === this
        // A secret never shows: stars while typing, so the length can be followed, and "set" with its tail otherwise.
        val shown =
            when {
                !setting.secret -> setting.value
                editing -> "*".repeat(minOf(setting.value.length, SECRET_STARS))
                else -> StringSetting.masked(setting.value)
            }
        Widgets.field(context, tr, boxLeft, y + 2, boxRight - boxLeft, h - 4, shown, "empty", editing, if (fieldHovered) 1f else 0f)
        if (fieldHovered) context.requestCursor(Cursors.TEXT)
    }

    override fun click(
        host: RowHost,
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        button: Int,
    ) = edit(host)

    fun edit(host: RowHost) {
        host.focus(this)
        original = setting.value
    }

    override val takesText get() = true

    override fun charTyped(
        host: RowHost,
        text: String,
    ) {
        if (text.none { it.isISOControl() } && setting.value.length + text.length <= setting.maxLength) setting.value += text
    }

    override fun keyPressed(
        host: RowHost,
        input: KeyEvent,
    ) {
        when {
            input.isPaste() -> setting.value = (setting.value + host.clipboard.filterNot { it.isISOControl() }).take(setting.maxLength)

            // Ctrl+Backspace takes the last word, like a normal text field.
            input.key == InputConstants.KEY_BACKSPACE && setting.value.isNotEmpty() ->
                setting.value = if (input.hasControlDown()) setting.value.trimEnd().dropLastWhile { !it.isWhitespace() } else setting.value.dropLast(1)

            input.key == InputConstants.KEY_ESCAPE -> {
                setting.value = original
                host.focus(null)
            }

            input.key == InputConstants.KEY_RETURN || input.key == InputConstants.KEY_NUMPADENTER -> host.focus(null)
        }
    }

    private companion object {
        /** Most stars a secret shows while typed; past this the field would only scroll. */
        const val SECRET_STARS = 32
    }
}
