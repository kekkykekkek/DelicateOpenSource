package dev.delicate.gui.windows

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

data class WindowBounds(
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
) {
    val right: Int get() = x + w
    val bottom: Int get() = y + h

    fun contains(
        mx: Double,
        my: Double,
    ) = mx >= x && mx < x + w && my >= y && my < y + h
}

/** One window of the ClickGUI's Windows or Waypoints tab. */
interface WindowPage {
    val id: String
    val order: Int

    val title: String
    val icon: Char

    /** The smallest the window can be resized to, title bar included. */
    val minW: Int get() = 140
    val minH: Int get() = 90

    fun render(
        context: GuiGraphicsExtractor,
        tr: Font,
        bounds: WindowBounds,
        mouseX: Int,
        mouseY: Int,
    )

    fun mouseClicked(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean = false

    fun mouseDragged(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean = false

    fun mouseReleased(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean = false

    fun charTyped(
        chr: Char?,
        modifiers: Int,
    ): Boolean = false

    fun wantsTextInput(): Boolean = false

    /** Another window was clicked: let go of any text field this one had focused. */
    fun blur() {}

    fun keyPressed(
        keyCode: Int,
        scanCode: Int,
        modifiers: Int,
    ): Boolean = false

    fun mouseScrolled(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        horizontal: Double,
        vertical: Double,
    ): Boolean = false
}
