package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import kotlin.math.roundToInt

/** What you are wearing and how close it is to breaking. */
class ArmorPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "armor",
        displayName = "Armor",
        // Above the hotbar, health and the held item's name, where the eye already goes for armour.
        anchorH = HudEditor.HAnchor.CENTER,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 0,
        offsetY = 66,
    ) {
    private val offhand = bool("Offhand", "Include what is in your off hand", true)
    private val percent = bool("Percent", "Show the durability left as a percentage", true)
    private val bar = bool("Bar", "Draw a durability bar under each piece", true)
    private val hideEmpty = bool("Hide Empty", "Leave out slots that have nothing in them", true)

    private val stacks = ArrayList<ItemStack>(5)

    /** Width of one piece's column: the icon, or the widest figure above it if that is wider. */
    private var slot = ICON

    override fun measure(tr: Font) {
        collect()

        if (stacks.isEmpty()) {
            element.w = MIN_W
            element.h = ICON + PAD * 2
            return
        }

        // Sized to "100" so the figures over neighbouring pieces never run into each other.
        slot = if (percent.value) maxOf(ICON, tr.fontWidth(WIDEST)) else ICON
        element.w = stacks.size * (slot + GAP) - GAP + PAD * 2
        element.h = ICON + PAD * 2 +
            (if (percent.value) tr.lineHeight + 1 else 0) +
            (if (bar.value) BAR_H + 1 else 0)
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        if (stacks.isEmpty()) {
            emptyPanel(context, theme)
            return
        }
        panel(context, theme)

        val textH = if (percent.value) tr.lineHeight + 1 else 0
        val iconY = element.y + PAD + textH

        for (i in stacks.indices) {
            val stack = stacks[i]
            val column = element.x + PAD + i * (slot + GAP)
            val x = column + (slot - ICON) / 2
            val fraction = durability(stack)

            if (percent.value && fraction >= 0f) {
                val text = "${(fraction * 100f).roundToInt()}"
                val textX = column + (slot - tr.fontWidth(text)) / 2
                context.drawFontShadow(tr, text, textX, element.y + PAD, ramp(1f - fraction))
            }

            context.item(stack, x, iconY)
            if (stack.count > 1) context.itemDecorations(tr, stack, x, iconY)

            if (!bar.value) continue

            val barY = iconY + ICON + 1
            Render2D.rect(context, x, barY, x + ICON, barY + BAR_H, BAR_BACK)
            if (fraction < 0f) continue

            val filled = (ICON * fraction).roundToInt().coerceIn(0, ICON)
            if (filled > 0) Render2D.rect(context, x, barY, x + filled, barY + BAR_H, ramp(1f - fraction))
        }
    }

    private fun collect() {
        stacks.clear()

        val player = mc.player ?: return

        for (slot in ARMOR) {
            val stack = player.getItemBySlot(slot)
            if (stack.isEmpty && hideEmpty.value) continue
            stacks.add(stack)
        }

        if (!offhand.value) return
        val off = player.getItemBySlot(EquipmentSlot.OFFHAND)
        if (!off.isEmpty || !hideEmpty.value) stacks.add(off)
    }

    /** Durability remaining as a fraction, or -1 for anything that cannot be damaged. */
    private fun durability(stack: ItemStack): Float {
        if (stack.isEmpty || !stack.isDamageableItem || stack.maxDamage <= 0) return -1f
        return (stack.maxDamage - stack.damageValue).toFloat() / stack.maxDamage.toFloat()
    }

    private companion object {
        val ARMOR = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

        const val ICON = 16
        const val GAP = 4
        const val WIDEST = "100"
        const val BAR_H = 2
        const val BAR_BACK = 0x99000000.toInt()
    }
}
