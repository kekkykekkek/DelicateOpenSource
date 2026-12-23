package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import net.minecraft.world.item.ItemStack

class InventoryPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "inventory",
        displayName = "Inventory",
        anchorH = HudEditor.HAnchor.RIGHT,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 2,
        offsetY = 38,
        defaultOn = false,
    ) {
    private val mode = enum("Mode", listOf("Outline", "Textured"), 0, "Draw the slots as an outline grid or with the vanilla slot texture")
    private val hotbar = bool("Hotbar", "Show the hotbar as a fourth row", true)
    private val outlineColor = color("Outline Color", "Colour of the slot grid in outline mode", ModColor(255, 255, 255, 90))
    private val decorations = bool("Decorations", "Draw stack counts and durability bars on the items", true)

    private val stacks = arrayOfNulls<ItemStack>(SLOTS)

    private val textured get() = mode.value == 1
    private val rows get() = if (hotbar.value) MAIN_ROWS + 1 else MAIN_ROWS

    override fun measure(tr: Font) {
        collect()

        element.w = COLUMNS * SLOT + PAD * 2
        element.h = rows * SLOT + (if (hotbar.value) HOTBAR_GAP else 0) + PAD * 2
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        panel(context, theme)

        val x0 = element.x + PAD
        val mainY = element.y + PAD
        val hotbarY = mainY + MAIN_ROWS * SLOT + HOTBAR_GAP

        if (textured) {
            sprites(context, x0, mainY, MAIN_ROWS)
            if (hotbar.value) sprites(context, x0, hotbarY, 1)
        } else {
            grid(context, x0, mainY, MAIN_ROWS, outlineColor.value.argb)
            if (hotbar.value) grid(context, x0, hotbarY, 1, outlineColor.value.argb)
        }

        // Hotbar is slots 0..8, main grid 9..35.
        for (i in MAIN_FIRST until SLOTS) {
            val local = i - MAIN_FIRST
            item(context, tr, stacks[i], x0 + local % COLUMNS * SLOT, mainY + local / COLUMNS * SLOT)
        }
        if (!hotbar.value) return
        for (i in 0 until COLUMNS) item(context, tr, stacks[i], x0 + i * SLOT, hotbarY)
    }

    private fun item(
        context: GuiGraphicsExtractor,
        tr: Font,
        stack: ItemStack?,
        x: Int,
        y: Int,
    ) {
        if (stack == null || stack.isEmpty) return
        context.item(stack, x + 1, y + 1)
        if (decorations.value) context.itemDecorations(tr, stack, x + 1, y + 1)
    }

    private fun sprites(
        context: GuiGraphicsExtractor,
        x0: Int,
        y0: Int,
        rowCount: Int,
    ) {
        for (r in 0 until rowCount) {
            for (c in 0 until COLUMNS) {
                context.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT_SPRITE, x0 + c * SLOT, y0 + r * SLOT, SLOT, SLOT, WHITE)
            }
        }
    }

    // Shared lines avoid doubled borders between slots.
    private fun grid(
        context: GuiGraphicsExtractor,
        x0: Int,
        y0: Int,
        rowCount: Int,
        argb: Int,
    ) {
        val w = COLUMNS * SLOT
        val h = rowCount * SLOT
        // One screen pixel wide, centred on the cell edges.
        val px = Render2D.pixel(context)
        val half = px / 2f
        for (c in 0..COLUMNS) {
            val x = x0 + c * SLOT + 0.5f
            Render2D.fill(context, x - half, y0 + 0.5f - half, x + half, y0 + h + 0.5f + half, argb)
        }
        for (r in 0..rowCount) {
            val y = y0 + r * SLOT + 0.5f
            Render2D.fill(context, x0 + 0.5f + half, y - half, x0 + w + 0.5f - half, y + half, argb)
        }
    }

    private fun collect() {
        val inventory = mc.player?.inventory
        for (i in 0 until SLOTS) stacks[i] = inventory?.getItem(i)
    }

    private companion object {
        val SLOT_SPRITE: Identifier = Identifier.withDefaultNamespace("container/slot")

        const val SLOT = 18
        const val COLUMNS = 9
        const val MAIN_ROWS = 3
        const val MAIN_FIRST = 9
        const val SLOTS = 36
        const val HOTBAR_GAP = 4
        const val WHITE = -1
    }
}
