package dev.delicate.module.modules.render

import dev.delicate.DelicateMod
import dev.delicate.event.EventBus
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.gui.GuiTheme
import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.hud.parts.AlertsPart
import dev.delicate.hud.parts.ArmorPart
import dev.delicate.hud.parts.ArrayListPart
import dev.delicate.hud.parts.CombatPart
import dev.delicate.hud.parts.CompassPart
import dev.delicate.hud.parts.CooldownsPart
import dev.delicate.hud.parts.CoordsPart
import dev.delicate.hud.parts.CountersPart
import dev.delicate.hud.parts.DurabilityPart
import dev.delicate.hud.parts.EffectsPart
import dev.delicate.hud.parts.EntityListPart
import dev.delicate.hud.parts.HolePart
import dev.delicate.hud.parts.InfoPart
import dev.delicate.hud.parts.InventoryPart
import dev.delicate.hud.parts.KeybindsPart
import dev.delicate.hud.parts.KeystrokesPart
import dev.delicate.hud.parts.LagPart
import dev.delicate.hud.parts.PlayerViewPart
import dev.delicate.hud.parts.PopsPart
import dev.delicate.hud.parts.QueuePart
import dev.delicate.hud.parts.RadarPart
import dev.delicate.hud.parts.TextPart
import dev.delicate.hud.parts.WatermarkPart
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.plugin.PluginManager
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** Everything the client draws on top of the game. */
class HudModule :
    Module(
        name = "HUD",
        description = "Draws the module list, the watermark and the on-screen readouts",
        category = Category.RENDER,
        bindable = false,
        hidden = true,
    ) {
    val background = bool("Background", "Draw a panel behind each element", true)
    val backgroundColor = color("Background Color", default = ModColor(10, 10, 20, 170))
    val rounding = int("Rounding", "Corner radius of the element panels", 4, 0, 10)
    val outline = bool("Outline", "Draw a line one pixel wide around each panel", true).visibleWhen { background.value }
    val outlineColor = color("Outline Color", default = ModColor(255, 255, 255, 28)).visibleWhen { background.value && outline.value }
    val labelColor = color("Label Color", default = ModColor(170, 170, 170, 255))
    val valueColor = color("Value Color", default = ModColor(255, 255, 255, 255))

    /** Parts plugins add, drawn after the client's own with the same theme. */
    private val pluginParts = ArrayList<HudPart>()

    fun addPluginPart(part: HudPart) {
        if (part !in pluginParts) pluginParts.add(part)
    }

    fun removePluginPart(part: HudPart) {
        pluginParts.remove(part)
        partFailures.remove(part)
        HudEditor.unregister(part.element)
    }

    /** Frames in a row each plugin part has failed to draw. */
    private val partFailures = HashMap<HudPart, Int>()

    private fun drawPluginPart(
        part: HudPart,
        context: GuiGraphicsExtractor,
        tr: Font,
        screenW: Int,
        screenH: Int,
    ) {
        try {
            part.draw(context, tr, screenW, screenH, theme)
            partFailures.remove(part)
        } catch (t: Throwable) {
            val failures = (partFailures[part] ?: 0) + 1
            partFailures[part] = failures
            if (failures == 1) DelicateMod.logger.error("[HUD] Plugin part ${part.element.id} failed to draw", t)
            if (failures == EventBus.FAULT_LIMIT) {
                part.toggle.value = false
                partFailures.remove(part)
                PluginManager.partFailed(part, t)
            }
        }
    }

    /** Registration order is the order the parts draw, are hit-tested in the editor, and appear in the settings list. */
    private val parts: List<HudPart> =
        listOf(
            WatermarkPart(this),
            ArrayListPart(this),
            InfoPart(this),
            CoordsPart(this),
            ArmorPart(this),
            CountersPart(this),
            InventoryPart(this),
            EffectsPart(this),
            RadarPart(this),
            KeybindsPart(this),
            LagPart(this),
            QueuePart(this),
            DurabilityPart(this),
            KeystrokesPart(this),
            EntityListPart(this),
            PlayerViewPart(this),
            CombatPart(this),
            PopsPart(this),
            HolePart(this),
            CooldownsPart(this),
            AlertsPart(this),
            CompassPart(this),
            TextPart(this),
        )

    private val theme = HudTheme()

    init {
        HudEditor.onReset { settings.forEach { it.reset() } }
    }

    override fun onEnable() {
        onEvent<RenderHudEvent> { event ->
            if (mc.player == null) return@onEvent

            theme.background = background.value
            theme.backgroundArgb = backgroundColor.value.argb
            theme.rounding = rounding.value
            theme.outline = outline.value
            theme.outlineArgb = outlineColor.value.argb
            theme.labelArgb = labelColor.value.argb
            theme.valueArgb = valueColor.value.argb
            theme.accentArgb = GuiTheme.flatAccent.argb

            val tr = mc.font
            val screenW = mc.window.guiScaledWidth
            val screenH = mc.window.guiScaledHeight

            for (part in parts) part.draw(event.context, tr, screenW, screenH, theme)
            for (part in pluginParts) drawPluginPart(part, event.context, tr, screenW, screenH)
        }
    }
}
