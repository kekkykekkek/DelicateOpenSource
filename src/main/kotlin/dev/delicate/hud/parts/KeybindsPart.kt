package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.Binds
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** Every module that has a key on it, so a bind can be checked without opening anything. */
class KeybindsPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "keybinds",
        displayName = "Keybinds",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 2,
        offsetY = 20,
        defaultOn = false,
    ) {
    private val enabledOnly = bool("Enabled Only", "List only modules that are currently on", false)

    private val rows = Rows()
    private val bound = ArrayList<Module>(16)

    /** Binds change only when the user changes one. */
    private var seenRevision = -1
    private var seenEnabledOnly = false

    override fun measure(tr: Font) {
        collect()
        measureRows(tr, rows)
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) = paintRows(context, tr, theme, rows)

    private fun collect() {
        val revision = revision()
        if (revision == seenRevision && enabledOnly.value == seenEnabledOnly) return

        seenRevision = revision
        seenEnabledOnly = enabledOnly.value

        rows.clear()
        bound.clear()

        for (module in ModuleManager.modules) {
            if (!Binds.isValid(module.key)) continue
            if (enabledOnly.value && !module.enabled) continue
            bound.add(module)
        }

        bound.sortBy { it.name }

        for (module in bound) {
            rows.add(
                module.name,
                Binds.label(module.key),
                labelArgb = if (module.enabled) ON else 0,
                valueArgb = KEY,
            )
        }
    }

    /** Cheap stand-in for a bind-changed event: the set of bound keys, summed. */
    private fun revision(): Int {
        var hash = 1
        for (module in ModuleManager.modules) {
            if (!Binds.isValid(module.key)) continue
            hash = hash * 31 + module.key
            hash = hash * 31 + if (module.enabled) 1 else 0
        }
        return hash
    }

    private companion object {
        const val ON = 0xFFB08CFF.toInt()
        const val KEY = 0xFFFFFFFF.toInt()
    }
}
