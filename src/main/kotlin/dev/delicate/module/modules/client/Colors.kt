package dev.delicate.module.modules.client

import dev.delicate.command.CommandManager
import dev.delicate.config.ConfigManager
import dev.delicate.config.GlobalSettings
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.gui.GuiTheme
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.ColorSource

/** One palette for the whole client. */
class Colors :
    Module(
        name = "Colors",
        description = "Shared palette every colour setting can sync to, and the colour of the ClickGUI itself",
        category = Category.CLIENT,
        bindable = false,
    ) {
    private val page = pages(PAGE_PALETTE, PAGE_ANIMATED, PAGE_GUI, PAGE_SYNC)

    val primary = color("Primary", "The client's main colour", ModColor(119, 68, 255, 255)).on(page, PAGE_PALETTE)
    val secondary =
        color("Secondary", "The colour that sits beside Primary", ModColor(60, 220, 200, 255)).on(page, PAGE_PALETTE)

    val followTheme =
        bool(
            "Accent Follows Theme",
            "Take Accent from the ClickGUI's own accent, so the menu and the world agree",
            true,
        ).on(page, PAGE_PALETTE)

    val accent =
        color("Accent", "The highlight colour", ModColor(255, 140, 60, 255))
            .on(page, PAGE_PALETTE) { !followTheme.value }

    val friend =
        color("Friend", "Friends, in every module that marks them out", ModColor(85, 255, 120, 255))
            .on(page, PAGE_PALETTE)
    val target =
        color("Target", "The player you are fighting, in every module that marks them out", ModColor(255, 70, 70, 255))
            .on(page, PAGE_PALETTE)
    val enemy =
        color("Enemy", "Players on your enemy list, in every module that marks them out", ModColor(255, 110, 20, 255))
            .on(page, PAGE_PALETTE)

    val rainbowSpeed = float("Rainbow Speed", "Degrees of hue per second", 60f, 5f, 360f).on(page, PAGE_ANIMATED)
    val rainbowSaturation =
        float("Rainbow Saturation", "How colourful the rainbow runs", 0.85f, 0.1f, 1f).on(page, PAGE_ANIMATED)
    val rainbowBrightness =
        float("Rainbow Brightness", "How bright the rainbow runs", 1f, 0.2f, 1f).on(page, PAGE_ANIMATED)

    val gradientStart = color("Gradient Start", default = ModColor(119, 68, 255, 255)).on(page, PAGE_ANIMATED)
    val gradientEnd = color("Gradient End", default = ModColor(60, 220, 200, 255)).on(page, PAGE_ANIMATED)
    val gradientSpeed =
        float("Gradient Speed", "Seconds for one pass between the two ends", 4f, 0.5f, 20f).on(page, PAGE_ANIMATED)

    val spread =
        float(
            "Spread",
            "How far apart on the rainbow or gradient two things a block apart sit, in degrees of a full sweep; " +
                "0 keeps everything in step. Used where a module draws many things at once, like ESP and Tracers",
            6f,
            0f,
            45f,
        ).on(page, PAGE_ANIMATED)

    val themeGui =
        bool(
            "Theme ClickGUI",
            "Colour the ClickGUI, its windows and the HUD's accent from the palette; off, they use Global Settings' own colours",
            true,
        ).on(page, PAGE_GUI)
    private val guiColor =
        enum(
            "GUI Colour",
            GUI_SOURCES.map { it.display },
            0,
            "Which palette entry the GUI is drawn in. Header, enabled, hover and border are darker shades of it",
        ).on(page, PAGE_GUI) { themeGui.value }
    val cascade =
        float(
            "Cascade",
            "On Rainbow or Gradient, how far along the sweep each row of the GUI is from the one above, in degrees, " +
                "so the colour flows down the columns; 0 colours the whole GUI the same",
            8f,
            0f,
            30f,
        ).on(page, PAGE_GUI) { themeGui.value && guiSource.animated }
    val glow =
        bool("Glow", "A haze of the GUI colour rising from the bottom of the screen behind the columns", false)
            .on(page, PAGE_GUI) { themeGui.value }
    val glowStrength =
        int("Glow Strength", "How strong the haze is at the bottom edge", 70, 10, 200)
            .on(page, PAGE_GUI) { themeGui.value && glow.value }

    /** The palette entry the GUI is drawn in. */
    val guiSource: ColorSource get() = GUI_SOURCES[guiColor.value.coerceIn(0, GUI_SOURCES.size - 1)]

    private val syncTo =
        enum(
            "Sync To",
            SYNC_TO,
            0,
            "What Apply points the colours at. Default puts each back on the source it started with",
        ).on(page, PAGE_SYNC)
    private val syncWhich =
        enum(
            "Sync Which",
            SYNC_WHICH,
            0,
            "Every colour in every module, only the friend, target or enemy ones, or only those still on their own picker",
        ).on(page, PAGE_SYNC)
    private val applySync =
        bool("Apply", "Point the chosen colours at the chosen source now; their own picked colours are kept", false)
            .on(page, PAGE_SYNC)

    override fun onRegister() {
        // Apply works as a button: it does its job on the next tick and pops back up.
        onEventPersistent<ClientTickEvent> {
            if (!applySync.value) return@onEventPersistent
            applySync.value = false
            syncAll()
        }
    }

    /**
     * The resolved accent: the palette's GUI Colour while the GUI is themed (never Accent itself, which would recurse),
     * otherwise the one from Global Settings.
     */
    fun accentRgb(): Int = when {
        !followTheme.value -> accent.custom.rgb
        themeGui.value -> GuiTheme.flatAccent.rgb
        else -> GlobalSettings.accentColor.rgb
    }

    /** Points every colour setting [syncWhich] picks at [syncTo]. The palette's own entries are left alone. */
    private fun syncAll() {
        val to = ColorSource.entries.firstOrNull { it.display == syncTo.current }
        var count = 0
        for (module in ModuleManager.modules) {
            if (module === this) continue
            for (setting in module.settings) {
                if (setting !is ColorSetting || !picks(setting)) continue
                val source = to ?: setting.defaultSource
                if (setting.source == source) continue
                setting.source = source
                count++
            }
        }
        if (count > 0) ConfigManager.markDirty()

        val noun = if (count == 1) "colour" else "colours"
        val result = if (to == null) "went back to where they started" else "now follow §f${to.display}"
        CommandManager.chat("§5[Colors] §7$count $noun $result")
    }

    private fun picks(setting: ColorSetting): Boolean = when (syncWhich.current) {
        WHICH_FRIEND -> setting.defaultSource == ColorSource.FRIEND
        WHICH_TARGET -> setting.defaultSource == ColorSource.TARGET
        WHICH_ENEMY -> setting.defaultSource == ColorSource.ENEMY
        WHICH_CUSTOM -> setting.source == ColorSource.CUSTOM
        else -> true
    }

    private companion object {
        const val PAGE_PALETTE = "Palette"
        const val PAGE_ANIMATED = "Animated"
        const val PAGE_GUI = "ClickGUI"
        const val PAGE_SYNC = "Sync All"

        const val TO_DEFAULT = "Default"

        /** What the GUI can be drawn in. Not Accent: with Accent Follows Theme that would read itself. */
        val GUI_SOURCES = listOf(ColorSource.PRIMARY, ColorSource.SECONDARY, ColorSource.RAINBOW, ColorSource.GRADIENT)

        /** Every palette source, then Custom, then each setting's own starting source. */
        val SYNC_TO =
            ColorSource.entries.filter { it != ColorSource.CUSTOM }.map { it.display } +
                listOf(ColorSource.CUSTOM.display, TO_DEFAULT)

        const val WHICH_ALL = "Every Colour"
        const val WHICH_FRIEND = "Friend Colours"
        const val WHICH_TARGET = "Target Colours"
        const val WHICH_ENEMY = "Enemy Colours"
        const val WHICH_CUSTOM = "Still Custom"
        val SYNC_WHICH = listOf(WHICH_ALL, WHICH_FRIEND, WHICH_TARGET, WHICH_ENEMY, WHICH_CUSTOM)
    }
}
