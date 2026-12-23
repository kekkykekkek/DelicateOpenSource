package dev.delicate.gui.kit

import dev.delicate.config.ConfigManager
import dev.delicate.config.GlobalSettings
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.Colors
import dev.delicate.module.setting.ModColor
import dev.delicate.render.ColorSource

/** Ready-made colour schemes for the menus. */
object Themes {
    class Preset(
        val name: String,
        val accent: Int,
        val background: Int,
        val text: Int = 0xFFFFFF,
    )

    val presets =
        listOf(
            Preset("Delicate", 0x7744FF, 0x080812),
            Preset("Amethyst", 0xB07CFF, 0x0C0915),
            Preset("Midnight", 0x4F7BFF, 0x070A14),
            Preset("Ocean", 0x1FB5CC, 0x061013),
            Preset("Emerald", 0x2FD98E, 0x06100B),
            Preset("Sunset", 0xFF8A3D, 0x110A06),
            Preset("Rose", 0xFF4F8E, 0x11070C),
            Preset("Crimson", 0xFF3F52, 0x110607),
            Preset("Mono", 0xE8E8F0, 0x0A0A0D),
            Preset("Paper", 0x6A4BFF, 0xF3F3F7, 0x1A1A22),
        )

    // How dark each shade is against the accent.
    private const val HEADER = 0.9f
    private const val ENABLED = 0.48f
    private const val HOVER = 0.35f
    private const val BORDER = 0.37f

    /** The preset the current colours came from, if they still match one. */
    fun current(): Preset? {
        val accent = accentRgb()
        val bg = GlobalSettings.backgroundColor
        val bgRgb = bg.rgb
        return presets.firstOrNull { it.accent == accent && it.background == bgRgb }
    }

    private fun accentRgb(): Int {
        val colors = ModuleManager.get<Colors>()
        val c = if (colors != null && colors.themeGui.value) colors.primary.custom else GlobalSettings.accentColor
        return c.rgb
    }

    fun apply(preset: Preset) {
        set(GlobalSettings.accentColor, preset.accent, 1f)
        set(GlobalSettings.headerColor, preset.accent, HEADER)
        set(GlobalSettings.enabledColor, preset.accent, ENABLED)
        set(GlobalSettings.hoverColor, preset.accent, HOVER)
        set(GlobalSettings.borderColor, preset.accent, BORDER)
        // A light background lifts the shades towards it instead, or they would read as stains.
        val light = Ui.luminance(preset.background) > 0.5f
        if (light) {
            lift(GlobalSettings.enabledColor, preset.background, 0.72f)
            lift(GlobalSettings.hoverColor, preset.background, 0.82f)
            lift(GlobalSettings.borderColor, preset.background, 0.70f)
        }
        val bg = GlobalSettings.backgroundColor
        bg.r = (preset.background shr 16) and 0xFF
        bg.g = (preset.background shr 8) and 0xFF
        bg.b = preset.background and 0xFF
        val text = GlobalSettings.textColor
        text.r = (preset.text shr 16) and 0xFF
        text.g = (preset.text shr 8) and 0xFF
        text.b = preset.text and 0xFF
        text.a = 255

        // The palette drives the GUI while it themes it.
        ModuleManager.get<Colors>()?.let { colors ->
            if (colors.themeGui.value) {
                colors.primary.source = ColorSource.CUSTOM
                set(colors.primary.custom, preset.accent, 1f)
            }
        }
        ConfigManager.markDirty()
    }

    private fun set(
        c: ModColor,
        rgb: Int,
        shade: Float,
    ) {
        c.r = (((rgb shr 16) and 0xFF) * shade).toInt().coerceIn(0, 255)
        c.g = (((rgb shr 8) and 0xFF) * shade).toInt().coerceIn(0, 255)
        c.b = ((rgb and 0xFF) * shade).toInt().coerceIn(0, 255)
        c.a = 255
    }

    private fun lift(
        c: ModColor,
        toward: Int,
        t: Float,
    ) {
        c.r = (c.r + (((toward shr 16) and 0xFF) - c.r) * t).toInt()
        c.g = (c.g + (((toward shr 8) and 0xFF) - c.g) * t).toInt()
        c.b = (c.b + ((toward and 0xFF) - c.b) * t).toInt()
    }
}
