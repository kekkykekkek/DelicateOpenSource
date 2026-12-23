package com.example.delicate

import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * A HUD part: placed in the HUD editor and drawn with the client's HUD theme while [owner] is on. Name it
 * `<plugin id>:<part>` so its place is kept while the plugin is not loaded.
 */
class ExampleHud(
    owner: ExampleModule,
) : HudPart(owner, "example-kotlin:ticks", "Example Ticks", HudEditor.HAnchor.LEFT, HudEditor.VAnchor.TOP, 4, 60) {
    private val module = owner
    private var text = ""

    override fun measure(tr: Font) {
        text = "Example: ${module.ticks / 20}s"
        element.w = tr.fontWidth(text) + PAD * 2
        element.h = tr.lineHeight + PAD * 2
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        panel(context, theme)
        context.drawFontShadow(tr, text, element.x + PAD, element.y + PAD, theme.valueArgb)
    }
}
