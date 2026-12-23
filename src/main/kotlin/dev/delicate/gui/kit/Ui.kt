package dev.delicate.gui.kit

import dev.delicate.config.GlobalSettings
import dev.delicate.gui.GuiTheme
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.ModColor
import dev.delicate.render.Render2D

/** The colours and sizes every Delicate menu is drawn with: the ClickGUI, its windows, the HUD editor. */
object Ui {
    /** [a] moved [t] of the way to [b], channel by channel, alpha included. */
    fun mix(
        a: Int,
        b: Int,
        t: Float,
    ): Int = Render2D.lerpArgb(a, b, t)

    fun alpha(
        color: Int,
        alpha: Int,
    ): Int = Render2D.withAlpha(color, alpha)

    fun fade(
        color: Int,
        factor: Float,
    ): Int = Render2D.scaleAlpha(color, factor)

    // ---- picked ----

    val accent: Int get() = GuiTheme.accent.argb(255)
    val header: Int get() = GuiTheme.header.argb(255)
    val enabled: Int get() = GuiTheme.enabled.argb(255)
    val hover: Int get() = GuiTheme.hover.argb(255)
    val border: Int get() = GuiTheme.border.argb(255)
    val text: Int get() = GlobalSettings.textColor.argb(255)

    /** The background as picked, its alpha included: how see-through the panels are. */
    val background: Int get() = GlobalSettings.backgroundColor.argb

    private val backgroundOpaque: Int get() = GlobalSettings.backgroundColor.argb(255)

    // ---- surfaces ----

    /** Panels and windows. */
    val surface: Int get() = background

    /** Things that sit on a panel: buttons, chips, the header in the minimal style. */
    val surfaceRaised: Int get() = alpha(mix(backgroundOpaque, text, 0.06f), maxOf(GlobalSettings.backgroundColor.a, 0xE6))

    /** Wells cut into a panel: open settings, text fields, list backgrounds. A shade darker on a light background. */
    val surfaceSunken: Int get() =
        alpha(mix(backgroundOpaque, 0xFF000000.toInt(), if (light) 0.06f else 0.38f), maxOf(GlobalSettings.backgroundColor.a, 0xE6))

    /** Whether the menus are on a light background. */
    val light: Boolean get() = luminance(backgroundOpaque) > 0.5f

    /** Pop-ups over everything: tooltips, menus. Never see-through, so what they cover can't bleed into them. */
    val surfaceOverlay: Int get() = mix(backgroundOpaque, text, 0.09f)

    // ---- lines ----

    /** The outline of a panel or window. */
    val outline: Int get() = alpha(mix(border, text, 0.10f), 0xE6)

    /** Rules inside a panel. */
    val separator: Int get() = alpha(text, 0x14)

    /** The outline of a control: a field, a chip, a button. */
    val controlOutline: Int get() = alpha(text, 0x1F)

    // ---- text ----

    val textPrimary: Int get() = text
    val textSecondary: Int get() = mix(text, backgroundOpaque, 0.36f)
    val textTertiary: Int get() = mix(text, backgroundOpaque, 0.58f)
    val textDisabled: Int get() = mix(text, backgroundOpaque, 0.72f)

    /** Text on an accent fill. */
    val onAccent: Int get() = if (luminance(accent) > 0.62f) 0xFF101018.toInt() else 0xFFFFFFFF.toInt()

    // ---- states ----

    /** Laid over a row under the cursor. */
    val hoverOverlay: Int get() = alpha(mix(hover, text, 0.18f), 0x5C)

    /** Laid over an enabled module's row. */
    val enabledOverlay: Int get() = alpha(enabled, 0x8C)

    /** A wash of the accent: selected rows, the track of a switch that is on. */
    val accentSoft: Int get() = alpha(accent, 0x38)

    val accentHover: Int get() = mix(accent, 0xFFFFFFFF.toInt(), 0.16f)

    val shadow: Int get() = 0x73000000

    val danger = 0xFFFF5A64.toInt()
    val success = 0xFF4ADE80.toInt()
    val warning = 0xFFFBBF24.toInt()

    // ---- sizes ----

    /** Corner radius of panels and windows: the ClickGUI's Rounding. */
    val radius: Int get() = ClickGuiModule.instance?.rounding?.value ?: 6

    /** Corner radius of controls inside them. */
    val controlRadius: Float get() = (radius * 0.6f).coerceIn(1f, 4f)

    /** How far a panel's shadow reaches. */
    const val SHADOW_BLUR = 10f

    /** Perceived brightness, 0 to 1. */
    fun luminance(color: Int): Float {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
    }
}
