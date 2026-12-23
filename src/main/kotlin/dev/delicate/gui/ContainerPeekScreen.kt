package dev.delicate.gui

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.mixin.accessor.AbstractContainerScreenAccessor
import dev.delicate.util.ContainerSlots
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.inventory.SlotWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.ShulkerBoxMenu
import net.minecraft.world.item.ItemStack

/** A read-only window onto a shulker box or ender chest you are only hovering. */
class ContainerPeekScreen(
    private val parent: Screen?,
    title: Component,
    items: List<ItemStack>,
    private val onPeek: (Screen, ItemStack) -> Boolean,
) : ShulkerBoxScreen(
    ShulkerBoxMenu(PEEK_CONTAINER_ID, Minecraft.getInstance().player!!.inventory, SimpleContainer(*paddedCopy(items))),
    Minecraft.getInstance().player!!.inventory,
    title,
) {
    override fun slotClicked(
        slot: SlotWidget?,
        slotId: Int,
        buttonNum: Int,
        containerInput: ContainerInput,
    ) {}

    override fun mouseClicked(
        event: MouseButtonEvent,
        doubleClick: Boolean,
    ): Boolean {
        if (minecraft.options.keyPickItem.matchesMouse(event)) {
            val slot = ContainerSlots.at(this, event.x(), event.y())
            if (slot != null && slot.hasItem()) {
                val _ = onPeek(this, slot.item)
            }
        }
        return true
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean = true

    override fun mouseDragged(
        event: MouseButtonEvent,
        dx: Double,
        dy: Double,
    ): Boolean = true

    override fun keyPressed(event: KeyEvent): Boolean {
        if (event.key == InputConstants.KEY_ESCAPE || minecraft.options.keyInventory.matches(event)) {
            onClose()
        }
        return true
    }

    override fun onClose() {
        // Deliberately not super: that tells the server to close its open container.
        minecraft.gui.setScreen(parent)
    }

    override fun isPauseScreen(): Boolean = false

    private companion object {
        /** No server container ever has this id; a stray click with it would simply be ignored. */
        const val PEEK_CONTAINER_ID = -1
        const val SIZE = 27

        fun paddedCopy(items: List<ItemStack>): Array<ItemStack> = Array(SIZE) { index -> items.getOrNull(index)?.copy() ?: ItemStack.EMPTY }
    }
}
