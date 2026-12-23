package dev.delicate.ui.licenses

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.drawFontShadowMono
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.font.monoWidth
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.render.Render2D
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.ConfirmLinkScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FontDescription
import net.minecraft.network.chat.Style
import net.minecraft.resources.Identifier
import java.net.URI

/** The licenses of the third-party work Delicate ships ([Licenses]): a list on the left, the full text on the right. */
class LicensesScreen(
    private val parent: Screen?,
) : Screen(Component.literal("Licenses")) {
    private var chosen = 0
    private var scroll = 0f

    /** The chosen license's text wrapped to the reading pane, kept until either changes. */
    private var wrapped: List<String> = emptyList()
    private var wrappedFor = -1
    private var wrappedWidth = -1

    // Laid out each frame, read by the mouse handlers.
    private var listX = 0
    private var listY = 0
    private var listW = 0
    private var paneX = 0
    private var paneY = 0
    private var paneW = 0
    private var paneH = 0
    private var linkBox = IntArray(4)
    private var doneBox = IntArray(4)

    override fun extractRenderState(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        delta: Float,
    ) {
        Anim.frame()
        val tr = font
        val cardW = minOf(width - 24, 560)
        val cardH = minOf(height - 24, 340)
        val x = (width - cardW) / 2
        val y = (height - cardH) / 2
        Widgets.panel(context, x, y, x + cardW, y + cardH, Ui.radius.toFloat())

        // Header.
        var hy = y + PAD
        context.drawFontShadowMono(tr, "OPEN SOURCE", x + PAD, hy, Ui.accent)
        hy += tr.lineHeight + 4
        context.text(tr, Component.literal("Licenses").setStyle(DISPLAY), x + PAD, hy, Ui.textPrimary, true)
        hy += 16
        val lede = "Delicate ships the fonts and icons below. Each license is shown in full."
        context.drawFontShadow(tr, Widgets.fitHead(tr, lede, cardW - PAD * 2), x + PAD, hy, Ui.textSecondary)
        hy += tr.lineHeight + 8
        Widgets.separator(context, x + PAD, x + cardW - PAD, hy)

        val bodyTop = hy + 10
        val bodyBottom = y + cardH - PAD - BUTTON_H - 8

        listX = x + PAD
        listY = bodyTop
        listW = (cardW * 0.3f).toInt().coerceIn(110, 160)
        Licenses.ENTRIES.forEachIndexed { i, entry ->
            val ry = listY + i * ROW_H
            val hot = mouseX >= listX && mouseX < listX + listW && mouseY >= ry && mouseY < ry + ROW_H
            val hover = Anim.bool("license" to i, hot, Anim.FAST)
            val fill =
                when {
                    i == chosen -> Ui.accentSoft
                    else -> Ui.fade(Ui.hoverOverlay, hover)
                }
            if (i == chosen || hover > 0.01f) {
                Render2D.fillRounded(context, listX.toFloat(), ry.toFloat(), (listX + listW).toFloat(), (ry + ROW_H - 2).toFloat(), Ui.controlRadius, fill)
            }
            context.drawFontShadow(tr, Widgets.fitHead(tr, entry.name, listW - 12), listX + 6, ry + 4, if (i == chosen) Ui.textPrimary else Ui.textSecondary)
            context.drawFontShadow(tr, Widgets.fitHead(tr, entry.short, listW - 12), listX + 6, ry + 4 + tr.lineHeight + 1, Ui.textTertiary)
            if (hot) context.requestCursor(Cursors.HAND)
        }

        // The chosen one: what it is, its license, a link, and the text.
        val entry = Licenses.ENTRIES[chosen]
        paneX = listX + listW + 12
        paneW = x + cardW - PAD - paneX
        context.drawFontShadow(tr, Widgets.fitHead(tr, entry.name, paneW), paneX, bodyTop, Ui.textPrimary)
        val chipY = bodyTop + tr.lineHeight + 4
        val chipH = tr.lineHeight + 4
        Widgets.chip(context, tr, paneX, chipY, chipH, entry.license.takeIf { Widgets.chipWidth(tr, it) <= paneW - 70 } ?: entry.short, Ui.accent, Ui.accentSoft)
        val licenseW = Widgets.chipWidth(tr, entry.license.takeIf { Widgets.chipWidth(tr, it) <= paneW - 70 } ?: entry.short)
        val linkLabel = "Website"
        val linkW = Widgets.buttonWidth(tr, linkLabel, Icons.SHARE, 5)
        val linkX = paneX + licenseW + 6
        val linkHot = mouseX >= linkX && mouseX < linkX + linkW && mouseY >= chipY && mouseY < chipY + chipH
        Widgets.button(context, tr, linkX, chipY, linkW, chipH, linkLabel, Icons.SHARE, Widgets.Style.GHOST, Anim.bool("license-link", linkHot, Anim.FAST))
        linkBox = intArrayOf(linkX, chipY, linkW, chipH)
        if (linkHot) context.requestCursor(Cursors.HAND)
        val about = "${entry.use} · © ${entry.holder}"
        context.drawFontShadow(tr, Widgets.fitHead(tr, about, paneW), paneX, chipY + chipH + 4, Ui.textTertiary)

        paneY = chipY + chipH + 4 + tr.lineHeight + 6
        paneH = (bodyBottom - paneY).coerceAtLeast(30)
        Render2D.fillRounded(context, paneX.toFloat(), paneY.toFloat(), (paneX + paneW).toFloat(), (paneY + paneH).toFloat(), Ui.controlRadius + 1f, Ui.surfaceSunken)
        Render2D.strokeRounded(context, paneX.toFloat(), paneY.toFloat(), (paneX + paneW).toFloat(), (paneY + paneH).toFloat(), Ui.controlRadius + 1f, Ui.controlOutline)
        val lines = wrap(paneW - TEXT_PAD * 2 - 6)
        val visible = ((paneH - TEXT_PAD * 2) / LINE_H).coerceAtLeast(1)
        scroll = scroll.coerceIn(0f, (lines.size - visible).coerceAtLeast(0).toFloat())
        Render2D.pushScissor(context, paneX + 1, paneY + 1, paneX + paneW - 1, paneY + paneH - 1)
        val first = scroll.toInt()
        for (i in first until minOf(lines.size, first + visible + 1)) {
            val ly = paneY + TEXT_PAD + (i - first) * LINE_H
            if (lines[i].isNotEmpty()) context.drawFontShadowMono(tr, lines[i], paneX + TEXT_PAD, ly, Ui.textSecondary)
        }
        Render2D.popScissor(context)
        Widgets.scrollbar(context, (paneX + paneW - 5).toFloat(), (paneY + 4).toFloat(), (paneY + paneH - 4).toFloat(), lines.size.toFloat(), visible.toFloat(), scroll, 1f)

        val doneW = Widgets.buttonWidth(tr, "Done").coerceAtLeast(64)
        val doneX = x + cardW - PAD - doneW
        val doneY = y + cardH - PAD - BUTTON_H
        val doneHot = mouseX >= doneX && mouseX < doneX + doneW && mouseY >= doneY && mouseY < doneY + BUTTON_H
        Widgets.button(context, tr, doneX, doneY, doneW, BUTTON_H, "Done", style = Widgets.Style.PRIMARY, hover = Anim.bool("license-done", doneHot, Anim.FAST))
        doneBox = intArrayOf(doneX, doneY, doneW, BUTTON_H)
        if (doneHot) context.requestCursor(Cursors.HAND)
        val note = "Fabric API and Fabric Language Kotlin are separate mods, under their own licenses."
        context.drawFontShadow(tr, Widgets.fitHead(tr, note, doneX - x - PAD * 2), x + PAD, doneY + (BUTTON_H - tr.lineHeight) / 2, Ui.textTertiary)
    }

    /** The chosen license's text, word-wrapped to [width] in the monospaced font, blank lines kept. */
    private fun wrap(width: Int): List<String> {
        if (wrappedFor == chosen && wrappedWidth == width) return wrapped
        val out = ArrayList<String>()
        for (paragraph in Licenses.text(Licenses.ENTRIES[chosen]).split('\n')) {
            if (paragraph.isBlank()) {
                out.add("")
                continue
            }
            var line = ""
            for (word in paragraph.trim().split(' ')) {
                val candidate = if (line.isEmpty()) word else "$line $word"
                if (font.monoWidth(candidate) <= width) {
                    line = candidate
                    continue
                }
                if (line.isNotEmpty()) out.add(line)
                // A word wider than the pane (a rule of dashes, a long address) is broken where it reaches the edge.
                var rest = word
                while (font.monoWidth(rest) > width && rest.length > 1) {
                    var cut = rest.length - 1
                    while (cut > 1 && font.monoWidth(rest.substring(0, cut)) > width) cut--
                    out.add(rest.substring(0, cut))
                    rest = rest.substring(cut)
                }
                line = rest
            }
            out.add(line)
        }
        wrapped = out
        wrappedFor = chosen
        wrappedWidth = width
        return out
    }

    private fun inside(
        box: IntArray,
        mx: Double,
        my: Double,
    ) = mx >= box[0] && mx < box[0] + box[2] && my >= box[1] && my < box[1] + box[3]

    override fun mouseClicked(
        click: MouseButtonEvent,
        doubled: Boolean,
    ): Boolean {
        if (click.button() != InputConstants.MOUSE_BUTTON_LEFT) return super.mouseClicked(click, doubled)
        val mx = click.x
        val my = click.y
        if (inside(doneBox, mx, my)) {
            onClose()
            return true
        }
        if (inside(linkBox, mx, my)) {
            ConfirmLinkScreen.confirmLinkNow(this, URI(Licenses.ENTRIES[chosen].url))
            return true
        }
        if (mx >= listX && mx < listX + listW && my >= listY) {
            val i = ((my - listY) / ROW_H).toInt()
            if (i in Licenses.ENTRIES.indices) {
                choose(i)
                return true
            }
        }
        return super.mouseClicked(click, doubled)
    }

    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        horizontal: Double,
        vertical: Double,
    ): Boolean {
        scroll -= (vertical * 3).toFloat()
        return true
    }

    override fun keyPressed(input: KeyEvent): Boolean {
        when (input.key()) {
            InputConstants.KEY_UP -> choose((chosen - 1).mod(Licenses.ENTRIES.size))
            InputConstants.KEY_DOWN -> choose((chosen + 1) % Licenses.ENTRIES.size)
            InputConstants.KEY_PAGEDOWN -> scroll += (paneH / LINE_H).toFloat()
            InputConstants.KEY_PAGEUP -> scroll -= (paneH / LINE_H).toFloat()
            else -> return super.keyPressed(input)
        }
        return true
    }

    private fun choose(i: Int) {
        if (i == chosen) return
        chosen = i
        scroll = 0f
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }

    override fun isPauseScreen(): Boolean = false

    private companion object {
        /** Google Sans Flex at 12 units, as the main menu uses it. */
        val DISPLAY: Style = Style.EMPTY.withFont(FontDescription.Resource(Identifier.fromNamespaceAndPath("delicate", "google_sans_display")))

        const val PAD = 14
        const val ROW_H = 26
        const val BUTTON_H = 18
        const val TEXT_PAD = 7
        const val LINE_H = 10
    }
}
