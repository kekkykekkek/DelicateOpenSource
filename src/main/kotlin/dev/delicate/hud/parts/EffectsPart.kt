package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffectUtil

/** Active potion effects, with the time left. */
class EffectsPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "effects",
        displayName = "Effects",
        anchorH = HudEditor.HAnchor.RIGHT,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 4,
        offsetY = 50,
    ) {
    private val amplifier = bool("Amplifier", "Show the level beside the name", true)
    private val coloured = bool("Colored", "Tint each row with that potion own color", true)
    private val hideAmbient = bool("Hide Ambient", "Leave out beacon and conduit effects", false)
    private val sort = enum("Sort", listOf("Duration", "Name"), 0, "Which order the rows are listed in")

    private val rows = Rows()
    private val scratch = ArrayList<MobEffectInstance>(8)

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
        rows.clear()
        scratch.clear()

        val player = mc.player ?: return
        val tickRate = mc.level?.tickRateManager()?.tickrate() ?: 20f

        for (effect in player.activeEffects) {
            if (hideAmbient.value && effect.isAmbient) continue
            scratch.add(effect)
        }

        // Shortest first, so whatever is about to lapse is the row nearest the anchor.
        if (sort.value == 0) {
            scratch.sortWith(compareBy { if (it.isInfiniteDuration) Int.MAX_VALUE else it.duration })
        } else {
            scratch.sortWith(compareBy { name(it) })
        }

        for (effect in scratch) {
            val label =
                if (amplifier.value && effect.amplifier > 0) {
                    "${name(effect)} ${roman(effect.amplifier + 1)}"
                } else {
                    name(effect)
                }

            val time =
                if (effect.isInfiniteDuration) {
                    INFINITE
                } else {
                    MobEffectUtil.formatDuration(effect, 1f, tickRate).string
                }

            val labelArgb = if (coloured.value) 0xFF000000.toInt() or effect.effect.value().color else 0
            val timeArgb = if (!effect.isInfiniteDuration && effect.duration < EXPIRING_TICKS) EXPIRING else 0

            rows.add(label, time, labelArgb = labelArgb, valueArgb = timeArgb)
        }
    }

    private fun name(effect: MobEffectInstance) = effect.effect.value().displayName.string

    /** Amplifiers past five never appear in practice, so the table stops where it stops. */
    private fun roman(level: Int) = if (level in 1..ROMAN.size) ROMAN[level - 1] else level.toString()

    private companion object {
        val ROMAN = arrayOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X")
        const val INFINITE = "**"
        const val EXPIRING_TICKS = 200
        const val EXPIRING = 0xFFFF6655.toInt()
    }
}
