package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.render.Render2D
import net.minecraft.client.KeyMapping
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** The movement keys and mouse buttons, lit while held, with clicks per second. */
class KeystrokesPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "keystrokes",
        displayName = "Keystrokes",
        anchorH = HudEditor.HAnchor.RIGHT,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 2,
        offsetY = 38,
        defaultOn = false,
    ) {
    private val mouse = bool("Mouse", "Show the mouse buttons with clicks per second", true)
    private val space = bool("Space", "Show the jump key", true)

    private val leftClicks = ArrayDeque<Long>()
    private val rightClicks = ArrayDeque<Long>()
    private var leftWas = false
    private var rightWas = false

    override fun measure(tr: Font) {
        element.w = KEY * 3 + GAP * 2 + PAD * 2
        var rows = 2
        if (mouse.value) rows++
        val h = rows * KEY + (rows - 1) * GAP + (if (space.value) SPACE_H + GAP else 0)
        element.h = h + PAD * 2
        count()
    }

    private fun count() {
        val now = System.currentTimeMillis()
        val options = mc.options
        val left = options.keyAttack.isDown
        val right = options.keyUse.isDown
        if (left && !leftWas) leftClicks.addLast(now)
        if (right && !rightWas) rightClicks.addLast(now)
        leftWas = left
        rightWas = right
        while (leftClicks.isNotEmpty() && now - leftClicks.first() > 1000) leftClicks.removeFirst()
        while (rightClicks.isNotEmpty() && now - rightClicks.first() > 1000) rightClicks.removeFirst()
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        val options = mc.options
        val x0 = element.x + PAD
        var y = element.y + PAD

        key(context, tr, theme, x0 + KEY + GAP, y, KEY, KEY, label(options.keyUp, "W"), options.keyUp.isDown)
        y += KEY + GAP
        key(context, tr, theme, x0, y, KEY, KEY, label(options.keyLeft, "A"), options.keyLeft.isDown)
        key(context, tr, theme, x0 + KEY + GAP, y, KEY, KEY, label(options.keyDown, "S"), options.keyDown.isDown)
        key(context, tr, theme, x0 + (KEY + GAP) * 2, y, KEY, KEY, label(options.keyRight, "D"), options.keyRight.isDown)
        y += KEY + GAP

        val full = KEY * 3 + GAP * 2
        if (mouse.value) {
            val half = (full - GAP) / 2
            key(context, tr, theme, x0, y, half, KEY, "${leftClicks.size} CPS", options.keyAttack.isDown, "LMB")
            key(context, tr, theme, x0 + half + GAP, y, full - half - GAP, KEY, "${rightClicks.size} CPS", options.keyUse.isDown, "RMB")
            y += KEY + GAP
        }
        if (space.value) {
            val pressed = options.keyJump.isDown
            surface(context, theme, x0, y, x0 + full, y + SPACE_H, KEY_RADIUS, if (pressed) theme.accentArgb else theme.backgroundArgb)
            val barW = full / 3f
            val barX = x0 + (full - barW) / 2f
            val barY = y + SPACE_H / 2f - 0.5f
            Render2D.fillRounded(context, barX, barY, barX + barW, barY + 1f, 0.5f, if (pressed) TEXT_ON else theme.valueArgb)
        }
    }

    private fun key(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        text: String,
        pressed: Boolean,
        title: String? = null,
    ) {
        surface(context, theme, x, y, x + w, y + h, KEY_RADIUS, if (pressed) theme.accentArgb else theme.backgroundArgb)
        val argb = if (pressed) TEXT_ON else theme.valueArgb
        if (title == null) {
            context.drawFontShadow(tr, text, x + (w - tr.fontWidth(text)) / 2, y + (h - tr.lineHeight) / 2 + 1, argb)
        } else {
            // Two lines don't fit a key this small, so the button name wins until it is clicked.
            val shown = if (text.startsWith("0 ")) title else text
            context.drawFontShadow(tr, shown, x + (w - tr.fontWidth(shown)) / 2, y + (h - tr.lineHeight) / 2 + 1, argb)
        }
    }

    /** The bound key's own name when it is one character, else the default letter. */
    private fun label(
        mapping: KeyMapping,
        fallback: String,
    ): String {
        val name = mapping.translatedKeyMessage.string
        return if (name.length == 1) name.uppercase() else fallback
    }

    private companion object {
        const val KEY = 18
        const val GAP = 2
        const val SPACE_H = 9
        const val KEY_RADIUS = 2.5f
        const val TEXT_ON = 0xFFFFFFFF.toInt()
    }
}
