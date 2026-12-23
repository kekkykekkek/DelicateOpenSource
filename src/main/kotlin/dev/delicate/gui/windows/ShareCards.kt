package dev.delicate.gui.windows

import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The cards the Configs window shows while an import waits or a share has come back. Kept out of windows/impl, where
 * every class is treated as a window page.
 */
object ShareCards {
    class Button(
        val id: String,
        val label: String,
        val style: Widgets.Style,
    )

    /** How far each window's card text is scrolled, in lines. */
    private val scrolled = HashMap<String, Int>()

    /** Lines that fit the last drawn card, and how many it had, so a scroll stops at the end. */
    private val room = HashMap<String, Pair<Int, Int>>()

    /** Scrolls [owner]'s card text by [lines]; false when there is nothing to scroll. */
    fun scroll(
        owner: String,
        lines: Int,
    ): Boolean {
        val (fits, total) = room[owner] ?: return false
        if (total <= fits) return false
        scrolled[owner] = ((scrolled[owner] ?: 0) + lines).coerceIn(0, total - fits)
        return true
    }

    /** Back to the top, for a new card. */
    fun reset(owner: String) {
        scrolled.remove(owner)
    }

    /**
     * A card over the whole window body: [title], an optional [big] line, [lines] wrapped and scrolled ([danger] picks
     * those in the danger colour), and right-aligned [buttons], each added to [zones] under its id.
     */
    fun draw(
        context: GuiGraphicsExtractor,
        tr: Font,
        zones: HitZones,
        owner: String,
        bounds: WindowBounds,
        title: String,
        big: String?,
        lines: List<String>,
        buttons: List<Button>,
        mouseX: Int,
        mouseY: Int,
        danger: (String) -> Boolean = { false },
    ) {
        val pad = WindowStyle.PAD
        val left = bounds.x + pad
        val right = bounds.right - pad
        val width = right - left
        var y = bounds.y + pad

        context.drawFontShadow(tr, Widgets.fitHead(tr, title, width), left, y, Ui.textPrimary)
        y += tr.lineHeight + 6

        if (big != null) {
            val h = WindowStyle.ROW_H + 4
            WindowKit.well(context, tr, left, y, width, h, null)
            val shown = Widgets.fitHead(tr, big, width - 8)
            context.drawFontShadow(tr, shown, left + (width - tr.fontWidth(shown)) / 2, y + (h - tr.lineHeight) / 2, Ui.accent)
            y += h + 6
        }

        val buttonY = bounds.bottom - pad - WindowStyle.BTN_H
        val textBottom = buttonY - 6
        val lineH = tr.lineHeight + 2
        val wrapped = lines.flatMap { line -> Widgets.wrap(tr, line, width - 8).map { it to danger(line) } }
        val fits = ((textBottom - y) / lineH).coerceAtLeast(1)
        room[owner] = fits to wrapped.size
        val first = (scrolled[owner] ?: 0).coerceIn(0, (wrapped.size - fits).coerceAtLeast(0))
        scrolled[owner] = first
        if (textBottom > y) {
            Render2D.pushScissor(context, left, y, right, textBottom)
            wrapped.drop(first).take(fits + 1).forEachIndexed { i, (text, red) ->
                context.drawFontShadow(tr, text, left + 4, y + i * lineH, if (red) Ui.danger else Ui.textSecondary)
            }
            Render2D.popScissor(context)
            if (wrapped.size > fits) {
                Widgets.scrollbar(context, right - 2f, y.toFloat(), textBottom.toFloat(), wrapped.size.toFloat(), fits.toFloat(), first.toFloat(), 1f)
            }
        }

        var bx = right
        for (button in buttons.asReversed()) {
            bx -= Widgets.buttonWidth(tr, button.label, null)
            WindowKit.button(context, tr, zones, owner, button.id, bx, buttonY, button.label, null, mouseX, mouseY, button.style)
            bx -= 4
        }
    }
}
