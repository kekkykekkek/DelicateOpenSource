package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.item.ItemStack
import kotlin.math.roundToInt

/* Small label-and-value readouts, each its own placeable element. */

/** Durability left on what is in your hands, as a number and a percentage. */
class DurabilityPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "durability",
        displayName = "Durability",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 2,
        offsetY = 94,
        defaultOn = false,
    ) {
    private val offhand = bool("Offhand", "Include the item in your off hand", false)
    private val numbers = bool("Numbers", "Show the uses left as well as the percentage", true)

    private val rows = Rows()

    override fun measure(tr: Font) {
        rows.clear()
        val player = mc.player
        if (player != null) {
            add("Main", player.mainHandItem)
            if (offhand.value) add("Off", player.offhandItem)
        }
        if (rows.size == 0) rows.add("Durability", NO_VALUE)
        measureRows(tr, rows)
    }

    private fun add(
        label: String,
        stack: ItemStack,
    ) {
        if (stack.isEmpty || !stack.isDamageableItem || stack.maxDamage <= 0) return
        val left = stack.maxDamage - stack.damageValue
        val fraction = left.toFloat() / stack.maxDamage
        val percent = "${(fraction * 100f).roundToInt()}%"
        rows.add(label, if (numbers.value) "$left · $percent" else percent, valueArgb = ramp(1f - fraction))
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) = paintRows(context, tr, theme, rows)
}

/** Queue position and a rough wait, only while a queue server has you waiting. */
class QueuePart(owner: Module) :
    HudPart(
        owner = owner,
        id = "queue",
        displayName = "Queue",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 2,
        offsetY = 60,
    ) {
    private val rows = Rows()

    override fun measure(tr: Font) {
        rows.clear()
        val queue = dev.delicate.util.ServerQueue
        // Out of a queue it draws nothing but keeps its size, so the editor can still place it.
        if (queue.inQueue && queue.position > 0) {
            rows.add("Queue", queue.position.toString(), valueArgb = ACCENT)
            rows.add("ETA", eta(queue.etaSeconds()))
            measureRows(tr, rows)
        }
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        if (rows.size == 0) return
        paintRows(context, tr, theme, rows)
    }

    private fun eta(seconds: Long): String {
        if (seconds <= 0) return NO_VALUE
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    private companion object {
        const val ACCENT = 0xFFFFD166.toInt()
    }
}
