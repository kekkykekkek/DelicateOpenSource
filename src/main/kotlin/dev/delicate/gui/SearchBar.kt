package dev.delicate.gui

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** The search field above the ClickGUI's columns, and the Arrange button beside it. */
internal class SearchBar {
    var query = ""
    var focused = false
    private var glow = 0f
    private var arrangeGlow = 0f

    fun draw(
        context: GuiGraphicsExtractor,
        tr: Font,
        sx: Int,
        sy: Int,
        mouseX: Int,
        mouseY: Int,
        classic: Boolean,
    ) {
        val hovered = mouseX >= sx && mouseX < sx + W && mouseY >= sy && mouseY < sy + H
        glow = ClickGui.approach(glow, if (hovered) 1f else 0f)

        if (classic) {
            ClassicLook.field(context, sx, sy, W, H, glow)
            val placeholder = query.isEmpty() && !focused
            val textY = sy + (H - tr.lineHeight) / 2
            context.drawFontShadow(tr, if (placeholder) "Search modules and settings..." else query, sx + 8, textY, if (placeholder) ClassicLook.TEXT_DIM else ClassicLook.SEARCH_TEXT)
            if (focused && (System.currentTimeMillis() / CARET_BLINK_MS) % 2 == 0L) {
                val caretX = sx + 8 + tr.fontWidth(query)
                Render2D.rect(context, caretX + 1, textY - 1, caretX + 2, textY + tr.lineHeight, Ui.accent)
            }
        } else {
            Render2D.softShadow(context, sx.toFloat(), sy + 1f, (sx + W).toFloat(), (sy + H + 1).toFloat(), H / 2f, 8f, Ui.fade(Ui.shadow, 0.8f))
            Widgets.field(context, tr, sx, sy, W, H, query, PLACEHOLDER, focused, glow, Icons.SEARCH)
        }
        if (hovered) context.requestCursor(Cursors.TEXT)

        // While searching, how many modules match, and a cross that clears the search.
        if (query.isNotEmpty()) {
            val matches = ClickGui.panels.sumOf { it.filteredModules(query).size }
            val clearX = sx + W - H
            val clearHovered = mouseX >= clearX && mouseX < sx + W && mouseY >= sy && mouseY < sy + H
            if (classic) {
                context.drawFontShadow(tr, "x", clearX + (H - tr.fontWidth("x")) / 2, sy + (H - tr.lineHeight) / 2, if (clearHovered) ClassicLook.TEXT else ClassicLook.TEXT_DIM)
            } else {
                Widgets.iconButton(context, tr, clearX + 2, sy + 2, H - 4, Icons.CLOSE, if (clearHovered) 1f else 0f)
            }
            val countText = if (matches == 1) "1 match" else "$matches matches"
            context.drawFontShadow(tr, countText, clearX - 2 - tr.fontWidth(countText), sy + (H - tr.lineHeight) / 2, if (matches == 0) Ui.danger else Ui.textTertiary)
            if (clearHovered) context.requestCursor(Cursors.HAND)
        } else if (!focused && !classic) {
            val hint = "Click to search"
            val hintX = sx + W - 7 - tr.fontWidth(hint)
            // Beside the placeholder, where Widgets.field starts it after the icon, and never over it.
            val placeholderEnd = sx + 5 + Icons.SIZE + 4 + tr.fontWidth(PLACEHOLDER)
            if (placeholderEnd + HINT_GAP <= hintX) context.drawFontShadow(tr, hint, hintX, sy + (H - tr.lineHeight) / 2, Ui.fade(Ui.textTertiary, 0.7f))
        }

        // Arrange: back to one tidy row, however the panels were dragged about.
        val ax = arrangeX(sx)
        val aw = arrangeW(tr, classic)
        val arrangeHovered = mouseX >= ax && mouseX < ax + aw && mouseY >= sy && mouseY < sy + H
        arrangeGlow = ClickGui.approach(arrangeGlow, if (arrangeHovered) 1f else 0f)
        if (classic) {
            ClassicLook.field(context, ax, sy, aw, H, arrangeGlow)
            context.drawFontShadow(tr, ARRANGE, ax + (aw - tr.fontWidth(ARRANGE)) / 2, sy + (H - tr.lineHeight) / 2, Render2D.lerpArgb(ClassicLook.TEXT_DIM, ClassicLook.TEXT, arrangeGlow))
        } else {
            Render2D.softShadow(context, ax.toFloat(), sy + 1f, (ax + aw).toFloat(), (sy + H + 1).toFloat(), Ui.controlRadius, 8f, Ui.fade(Ui.shadow, 0.8f))
            Widgets.button(context, tr, ax, sy, aw, H, ARRANGE, Icons.GRID, hover = arrangeGlow)
        }
        if (arrangeHovered) context.requestCursor(Cursors.HAND)
    }

    /** A click on the field focuses it, or on its cross clears it; one anywhere else lets it go. True when the field took it. */
    fun click(
        sx: Int,
        sy: Int,
        mx: Double,
        my: Double,
    ): Boolean {
        if (mx >= sx && mx < sx + W && my >= sy && my < sy + H) {
            // The cross at the end clears what was typed.
            if (query.isNotEmpty() && mx >= sx + W - H) {
                query = ""
                return true
            }
            focused = true
            return true
        }
        focused = false
        return false
    }

    /** Whether ([mx], [my]) is on the Arrange button of a bar at ([sx], [sy]). */
    fun onArrange(
        tr: Font,
        sx: Int,
        sy: Int,
        mx: Double,
        my: Double,
        classic: Boolean,
    ): Boolean {
        val ax = arrangeX(sx)
        return mx >= ax && mx < ax + arrangeW(tr, classic) && my >= sy && my < sy + H
    }

    /** Backspace, Escape and Enter while the field has the keyboard. */
    fun keyPressed(key: Int) {
        when (key) {
            InputConstants.KEY_BACKSPACE -> if (query.isNotEmpty()) query = query.dropLast(1)

            InputConstants.KEY_ESCAPE -> {
                focused = false
                query = ""
            }

            InputConstants.KEY_RETURN -> focused = false
        }
    }

    private fun arrangeX(sx: Int) = sx + W + 4

    private fun arrangeW(
        tr: Font,
        classic: Boolean,
    ) = if (classic) tr.fontWidth(ARRANGE) + 16 else Widgets.buttonWidth(tr, ARRANGE, Icons.GRID)

    companion object {
        const val W = 200
        const val H = 18
        private const val ARRANGE = "Arrange"
        private const val PLACEHOLDER = "Search modules and settings"
        private const val HINT_GAP = 6
        private const val CARET_BLINK_MS = 500L
    }
}
