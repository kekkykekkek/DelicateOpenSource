package dev.delicate.util

import dev.delicate.mixin.accessor.AbstractContainerScreenAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.Slot

/**
 * Which slot of a container screen is at a point: the first active slot whose 16-pixel square, plus a pixel all round,
 * holds it. 26.4 made slots into widgets and has no lookup by point.
 */
object ContainerSlots {
    private const val SIZE = 16

    fun at(
        screen: AbstractContainerScreen<*>,
        x: Double,
        y: Double,
    ): Slot? {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val panel = screen as Any as AbstractContainerScreenAccessor
        val lx = x - panel.getLeftPos()
        val ly = y - panel.getTopPos()
        return screen.menu.slots.firstOrNull { slot ->
            slot.isActive && lx >= slot.x - 1 && lx < slot.x + SIZE + 1 && ly >= slot.y - 1 && ly < slot.y + SIZE + 1
        }
    }

    /** The slot under the mouse now, as vanilla 26.4 works out its hovered slot. */
    fun hovered(screen: AbstractContainerScreen<*>): Slot? {
        val mc = Minecraft.getInstance()
        return at(screen, mc.mouseHandler.getScaledXPos(mc.window), mc.mouseHandler.getScaledYPos(mc.window))
    }
}
