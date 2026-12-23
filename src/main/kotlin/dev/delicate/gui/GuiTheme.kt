package dev.delicate.gui

import dev.delicate.config.GlobalSettings
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.Colors
import dev.delicate.module.setting.ModColor
import dev.delicate.render.ColorSync

/** The colours the menus draw their accents with. */
object GuiTheme {
    private val colors: Colors? get() = ModuleManager.get<Colors>()

    /** Where the colours are read, in rows down the screen. Zero outside a cascade. */
    private var rows = 0.0

    private val scratch = ModColor()
    private val accentOut = ModColor()
    private val headerOut = ModColor()
    private val enabledOut = ModColor()
    private val hoverOut = ModColor()
    private val borderOut = ModColor()
    private val flatOut = ModColor()

    /** Whether the palette is colouring the menus. */
    val themed: Boolean get() = colors?.themeGui?.value == true

    val accent: ModColor get() = pick(GlobalSettings.accentColor, accentOut, 1f, rows)
    val header: ModColor get() = pick(GlobalSettings.headerColor, headerOut, HEADER, rows)
    val enabled: ModColor get() = pick(GlobalSettings.enabledColor, enabledOut, ENABLED, rows)
    val hover: ModColor get() = pick(GlobalSettings.hoverColor, hoverOut, HOVER, rows)
    val border: ModColor get() = pick(GlobalSettings.borderColor, borderOut, BORDER, rows)

    /** The accent as it is at the top of the cascade, for things that are not drawn in rows (the HUD, say). */
    val flatAccent: ModColor get() = pick(GlobalSettings.accentColor, flatOut, 1f, 0.0)

    /** Colors' Glow for the bottom edge behind the GUI, as ARGB at full strength; 0 when it is off. */
    val glowArgb: Int get() {
        val module = colors ?: return 0
        if (!module.themeGui.value || !module.glow.value) return 0
        val c = flatAccent
        return (module.glowStrength.value.coerceIn(0, 255) shl 24) or c.rgb
    }

    /** Reads the colours that follow as for something drawn at [y] on screen. */
    fun row(y: Int) {
        rows = y.toDouble() / Panel.SETTING_HEIGHT.coerceAtLeast(1)
    }

    /** Back to the colours with no cascade. */
    fun flat() {
        rows = 0.0
    }

    private fun pick(
        picked: ModColor,
        out: ModColor,
        shade: Float,
        at: Double,
    ): ModColor {
        val module = colors ?: return picked
        if (!module.themeGui.value) return picked

        val turns = if (at == 0.0) 0.0 else (at * module.cascade.value / 360.0) % 1.0
        ColorSync.resolveShifted(module.guiSource, 0xFF, scratch, turns)
        // Shaded towards the background rather than black, so a light background doesn't get dark stains.
        val bg = GlobalSettings.backgroundColor
        out.r = (bg.r + (scratch.r - bg.r) * shade).toInt().coerceIn(0, 255)
        out.g = (bg.g + (scratch.g - bg.g) * shade).toInt().coerceIn(0, 255)
        out.b = (bg.b + (scratch.b - bg.b) * shade).toInt().coerceIn(0, 255)
        out.a = picked.a
        return out
    }

    // How dark each shade is against the accent.
    private const val HEADER = 0.9f
    private const val ENABLED = 0.48f
    private const val HOVER = 0.35f
    private const val BORDER = 0.37f
}
