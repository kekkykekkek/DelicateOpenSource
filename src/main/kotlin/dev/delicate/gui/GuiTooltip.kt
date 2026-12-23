package dev.delicate.gui

import dev.delicate.config.GlobalSettings
import dev.delicate.gui.kit.Widgets
import dev.delicate.gui.settings.ColorRow
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.ClickGuiModule
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.KeybindSetting
import dev.delicate.module.setting.Setting
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** The ClickGUI's description box: a module's as soon as the cursor is on it, a setting's once the cursor has rested there. */
internal class GuiTooltip {
    private data class Tip(
        val title: String,
        val body: String,
    )

    private var target: Tip? = null
    private var shown: Tip? = null
    private var alpha = 0f

    /** The setting under the cursor this frame, and since when, for its delayed tooltip. */
    var hoveredSetting: Setting<*>? = null
    private var settingTipFor: Setting<*>? = null
    private var settingTipSince = 0L

    /** Forgets what was under the cursor last frame. */
    fun beginFrame() {
        target = null
        hoveredSetting = null
    }

    fun offer(
        title: String,
        body: String,
    ) {
        target = Tip(title, body)
    }

    /** A setting's description, once the cursor has rested on it; none while [busy] dragging. */
    fun claimSettingTip(busy: Boolean) {
        val setting = hoveredSetting
        if (setting !== settingTipFor) {
            settingTipFor = setting
            settingTipSince = System.currentTimeMillis()
        }
        if (setting == null || target != null || busy) return
        if (ClickGuiModule.instance?.tooltips?.value == false) return
        val body =
            when (setting) {
                is ColorSetting -> "${setting.description} ${ColorRow.CLIPBOARD_HINT}".trim()
                is KeybindSetting -> ModuleManager.bindClashes(setting.value, setting).let { if (it.isEmpty()) setting.description else "${setting.description}. Also on this key: ${it.joinToString()}" }
                else -> setting.description
            }
        if (body.isEmpty()) return
        if (System.currentTimeMillis() - settingTipSince < SETTING_DELAY_MS) return
        target = Tip(setting.name, body)
    }

    /** Fades the box in beside the cursor, kept inside a [vw] by [vh] screen. */
    fun draw(
        context: GuiGraphicsExtractor,
        tr: Font,
        mouseX: Int,
        mouseY: Int,
        vw: Int,
        vh: Int,
    ) {
        val target = target
        if (target != null) shown = target
        alpha = ClickGui.approach(alpha, if (target != null) 1f else 0f, ANIM_RATE)

        val tip = shown ?: return
        if (alpha < 0.01f) return

        val lines = Widgets.wrap(tr, tip.body, MAX_W)
        val (boxW, boxH) = Widgets.tooltipSize(tr, tip.title, lines)

        var tx = mouseX + 12
        var ty = mouseY + 12
        if (tx + boxW > vw - 4) tx = (mouseX - 12 - boxW).coerceAtLeast(4)
        if (ty + boxH > vh - 4) ty = (mouseY - 12 - boxH).coerceAtLeast(4)

        val eased = GlobalSettings.ease(alpha)
        ty += ((1f - eased) * 3f).toInt()
        Widgets.tooltip(context, tr, tx, ty, tip.title, lines, eased)
    }

    fun clear() {
        target = null
        shown = null
        alpha = 0f
    }

    private companion object {
        const val MAX_W = 170
        const val ANIM_RATE = 22f

        /** How long the cursor rests on a setting before its description shows. */
        const val SETTING_DELAY_MS = 450L
    }
}
