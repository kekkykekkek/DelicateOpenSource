package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** How much of the things that keep you alive you are actually carrying. */
class CountersPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "counters",
        displayName = "Counters",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 4,
        offsetY = 75,
        defaultOn = false,
    ) {
    private val totems = bool("Totems", "Count totems of undying", true)
    private val crystals = bool("Crystals", "Count end crystals", true)
    private val gapples = bool("Gapples", "Count enchanted golden apples", true)
    private val obsidian = bool("Obsidian", "Count obsidian", true)
    private val pearls = bool("Pearls", "Count ender pearls", false)
    private val xp = bool("XP", "Count bottles of enchanting", false)
    private val anchors = bool("Anchors", "Count respawn anchors and glowstone", false)
    private val webs = bool("Webs", "Count cobwebs", false)
    private val lowAt = int("Low At", "Below this many, the count turns amber", 4, 1, 32)
    private val hideZero = bool("Hide Zero", "Leave out anything you are not carrying", false)

    private val icons = ArrayList<ItemStack>(10)
    private val counts = ArrayList<Int>(10)

    /** One stack per item, kept so the icon row allocates nothing per frame. */
    private val stacks = HashMap<Item, ItemStack>(10)

    override fun measure(tr: Font) {
        collect()

        if (icons.isEmpty()) {
            element.w = MIN_W
            element.h = ICON + PAD * 2
            return
        }

        element.w = icons.size * (ICON + GAP) - GAP + PAD * 2
        element.h = ICON + tr.lineHeight + 1 + PAD * 2
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        panel(context, theme)
        if (icons.isEmpty()) return

        val iconY = element.y + PAD
        val textY = iconY + ICON + 1

        for (i in icons.indices) {
            val x = element.x + PAD + i * (ICON + GAP)
            context.item(icons[i], x, iconY)

            val count = counts[i]
            val text = count.toString()
            val textX = x + (ICON - tr.fontWidth(text)) / 2
            context.drawFontShadow(tr, text, textX, textY, countColour(count))
        }
    }

    private fun countColour(count: Int) = when {
        count <= 0 -> EMPTY
        count < lowAt.value -> LOW
        else -> FINE
    }

    private fun collect() {
        icons.clear()
        counts.clear()

        if (mc.player == null) return

        add(totems.value, Items.TOTEM_OF_UNDYING, count(Items.TOTEM_OF_UNDYING))
        add(crystals.value, Items.END_CRYSTAL, count(Items.END_CRYSTAL))
        add(gapples.value, Items.ENCHANTED_GOLDEN_APPLE, count(Items.ENCHANTED_GOLDEN_APPLE))
        add(obsidian.value, Items.OBSIDIAN, count(Items.OBSIDIAN))
        add(pearls.value, Items.ENDER_PEARL, count(Items.ENDER_PEARL))
        add(xp.value, Items.EXPERIENCE_BOTTLE, count(Items.EXPERIENCE_BOTTLE))
        // Anchors are useless without the glowstone that charges them, so they count as a pair.
        add(anchors.value, Items.RESPAWN_ANCHOR, minOf(count(Items.RESPAWN_ANCHOR), count(Items.GLOWSTONE)))
        add(webs.value, Items.COBWEB, count(Items.COBWEB))
    }

    private fun add(
        shown: Boolean,
        item: Item,
        count: Int,
    ) {
        if (!shown) return
        if (count == 0 && hideZero.value) return
        icons.add(stacks.getOrPut(item) { ItemStack(item) })
        counts.add(count)
    }

    private fun count(item: Item): Int {
        val player = mc.player ?: return 0
        var total = 0

        for (stack in player.inventory.nonEquipmentItems) {
            if (stack.`is`(item)) total += stack.count
        }
        val off = player.offhandItem
        if (off.`is`(item)) total += off.count

        return total
    }

    private companion object {
        const val ICON = 16
        const val GAP = 2
        const val EMPTY = 0xFFFF5555.toInt()
        const val LOW = 0xFFFFC14D.toInt()
        const val FINE = 0xFFFFFFFF.toInt()
    }
}
