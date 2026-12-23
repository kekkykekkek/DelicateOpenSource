package dev.delicate.render.tooltip

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import net.minecraft.world.inventory.tooltip.TooltipComponent
import net.minecraft.world.item.ItemStack

/** A container's slots drawn inside its tooltip. */
class ContainerPreview(
    private val items: List<ItemStack>,
    /** Opaque RGB the slot sprite is multiplied by; white leaves it vanilla grey. */
    private val tint: Int,
) : TooltipComponent,
    ClientTooltipComponent {
    private val rows = ((items.size + COLUMNS - 1) / COLUMNS).coerceAtLeast(1)

    override fun getHeight(font: Font): Int = rows * SLOT + BOTTOM_GAP

    override fun getWidth(font: Font): Int = COLUMNS * SLOT

    override fun extractImage(
        font: Font,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        graphics: GuiGraphicsExtractor,
    ) {
        val color = OPAQUE or tint

        for (index in 0 until rows * COLUMNS) {
            val slotX = x + index % COLUMNS * SLOT
            val slotY = y + index / COLUMNS * SLOT
            graphics.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT_SPRITE, slotX, slotY, SLOT, SLOT, color)

            val stack = items.getOrNull(index) ?: continue
            if (stack.isEmpty) continue
            graphics.item(stack, slotX + 1, slotY + 1)
            graphics.itemDecorations(font, stack, slotX + 1, slotY + 1)
        }
    }

    private companion object {
        val SLOT_SPRITE: Identifier = Identifier.withDefaultNamespace("container/slot")
        const val SLOT = 18
        const val COLUMNS = 9
        const val BOTTOM_GAP = 2
        const val OPAQUE = 0xFF shl 24
    }
}
