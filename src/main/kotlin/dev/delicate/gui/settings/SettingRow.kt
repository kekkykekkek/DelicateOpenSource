package dev.delicate.gui.settings

import dev.delicate.gui.Panel
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.EntityListSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.FloatSetting
import dev.delicate.module.setting.IntSetting
import dev.delicate.module.setting.KeybindSetting
import dev.delicate.module.setting.RangeSetting
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.StringSetting
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.KeyEvent
import kotlin.math.abs

/** What a setting row needs from the screen it sits in. */
internal interface RowHost {
    val font: Font

    /** Eases [current] toward [target] on the screen's frame clock. */
    fun approach(
        current: Float,
        target: Float,
        rate: Float,
    ): Float

    /** The row taking keys and typed text, if any. */
    val focused: SettingRow<*>?

    /** Gives [row] the keyboard; whoever had it lets go first, keeping what they had typed. */
    fun focus(row: SettingRow<*>?)

    /** The row a held mouse button is dragging, if any. */
    val dragging: SettingRow<*>?

    fun startDrag(row: SettingRow<*>)

    /** A GUI x in screen pixels; sliders follow the cursor in screen space so the GUI's own resizing can't feed back. */
    fun projectX(x: Double): Double

    val uiScale: Float

    /** A key a bind prompt just took, which the open-key handler must not also act on. */
    fun keyBound(key: Int)

    /** The clipboard, read and written. */
    var clipboard: String

    /** Whether a search matched [setting], to pick it out. */
    fun highlighted(setting: Setting<*>): Boolean
}

/**
 * One setting's row in the ClickGUI: its height, drawing and input. Made once per setting by [SettingRows], keeping its
 * own animation and open state.
 */
internal abstract class SettingRow<S : Setting<*>>(
    val setting: S,
) {
    /** Eased hover over the part of the row the name sits in. */
    protected var hover = Float.NaN

    open fun height(host: RowHost): Int = Panel.SETTING_HEIGHT

    /** The top part of the row the name sits in: all of it, except for pickers that open beneath their name. */
    open fun labelHeight(height: Int): Int = height

    fun draw(
        host: RowHost,
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
    ) {
        val h = height(host)
        val labelH = labelHeight(h)
        val hovered = mx >= x && mx < x + w && my >= y && my < y + labelH
        hover = ease(host, hover, if (hovered) 1f else 0f)
        RowKit.background(context, x, y, w, labelH, hover)
        paint(host, context, x, y, w, h, mx, my)
    }

    protected abstract fun paint(
        host: RowHost,
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mx: Double,
        my: Double,
    )

    /** A press anywhere in the row; [button] as InputConstants numbers it. */
    open fun click(
        host: RowHost,
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        button: Int,
    ) {}

    /** The mouse moved with the button held after [click] started a drag; [screenX] is the cursor in screen pixels. */
    open fun dragTo(
        host: RowHost,
        mx: Double,
        my: Double,
        screenX: Double,
    ) {}

    /** The wheel over the row; true when the row used it. */
    open fun scroll(
        x: Int,
        y: Int,
        w: Int,
        mx: Double,
        my: Double,
        vertical: Double,
    ): Boolean = false

    /** Whether the focused row is typing text, for the game's text input state. */
    open val takesText: Boolean get() = false

    open fun charTyped(
        host: RowHost,
        text: String,
    ) {}

    /** A key while focused; every key is swallowed so typing never fires keybinds or closes the GUI. */
    open fun keyPressed(
        host: RowHost,
        input: KeyEvent,
    ) {}

    open fun keyReleased(
        host: RowHost,
        input: KeyEvent,
    ): Boolean = false

    /** A non-left mouse button while focused; true when the row took it. */
    open fun focusedMouse(
        host: RowHost,
        button: Int,
        modifiers: Int,
    ): Boolean = false

    /** Focus moved on: [keep] keeps what was typed (a click elsewhere), otherwise it is dropped. */
    open fun blur(keep: Boolean) {}

    /** Forgets eased state, as the GUI closes. */
    open fun settle() {
        hover = Float.NaN
    }

    /** Eases toward [target], starting there when [current] has not been set yet. */
    protected fun ease(
        host: RowHost,
        current: Float,
        target: Float,
        rate: Float = RowKit.ANIM_RATE,
    ): Float = when {
        current.isNaN() -> target
        abs(target - current) < 0.002f -> target
        else -> host.approach(current, target, rate)
    }
}

/** The row for every setting, made the first time it is asked for. */
internal object SettingRows {
    private val rows = HashMap<Setting<*>, SettingRow<*>>()

    fun of(setting: Setting<*>): SettingRow<*> = rows.getOrPut(setting) { create(setting) }

    private fun create(setting: Setting<*>): SettingRow<*> = when (setting) {
        is BooleanSetting -> ToggleRow(setting)
        is KeybindSetting -> BindRow(setting)
        is EnumSetting -> ChoiceRow(setting)
        is StringSetting -> TextRow(setting)
        is IntSetting -> SliderRow(setting)
        is FloatSetting -> SliderRow(setting)
        is RangeSetting -> RangeRow(setting)
        is ColorSetting -> ColorRow(setting)
        is EntityListSetting -> ListRow(setting)
    }

    fun settleAll() = rows.values.forEach { it.settle() }
}

/** Measurements and drawing shared by the setting rows. */
internal object RowKit {
    /** Left and right padding of a setting's text inside its row, clear of the accent rail. */
    const val TEXT_INSET = 9

    /** Space kept between a setting's name and its value. */
    const val VALUE_GAP = 6

    /** The most of a row a value may take before it is cut as well. */
    const val VALUE_MAX_SHARE = 0.45f

    /** Space between the right edge of a settings row and the control on it. */
    const val RIGHT_INSET = 8

    const val ANIM_RATE = 14f
    const val CARET_BLINK_MS = 500L

    val setText get() = Ui.mix(Ui.textPrimary, Ui.textSecondary, 0.25f)
    val textOn get() = Ui.textPrimary
    val textOff get() = Ui.textSecondary
    val textDim get() = Ui.textTertiary

    /** A row's hover wash; the well and its rail are drawn once behind every row. */
    fun background(
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        hover: Float,
    ) {
        if (hover <= 0.002f) return
        Render2D.fill(context, x + 5f, y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), Ui.fade(Ui.hoverOverlay, hover * 0.8f))
    }

    /** A setting's name from the left, cut short with an ellipsis at [right]; a search match shows in the accent. */
    fun drawName(
        context: GuiGraphicsExtractor,
        tr: Font,
        name: String,
        x: Int,
        textY: Int,
        right: Int,
        hover: Float = 0f,
        highlight: Boolean = false,
    ): Int {
        val left = x + TEXT_INSET
        val shown = Widgets.fitHead(tr, name, (right - left).coerceAtLeast(0))
        val color = if (highlight) Ui.mix(Ui.accent, Ui.accentHover, hover) else Ui.mix(setText, textOn, hover)
        context.drawFontShadow(tr, shown, left, textY, color)
        return left + tr.fontWidth(shown)
    }

    fun drawNameColored(
        context: GuiGraphicsExtractor,
        tr: Font,
        name: String,
        x: Int,
        textY: Int,
        right: Int,
        color: Int,
    ) {
        val left = x + TEXT_INSET
        context.drawFontShadow(tr, Widgets.fitHead(tr, name, (right - left).coerceAtLeast(0)), left, textY, color)
    }

    fun caret(): String = if ((System.currentTimeMillis() / CARET_BLINK_MS) % 2 == 0L) "_" else " "
}
