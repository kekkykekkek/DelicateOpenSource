package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.util.ServerStats
import dev.delicate.util.anticheat.AntiCheatConfig
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** A warning when the server stops answering, or when the area around you freezes while the rest of it runs on. */
class LagPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "lag",
        displayName = "Lag Warning",
        anchorH = HudEditor.HAnchor.CENTER,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 0,
        offsetY = 30,
    ) {
    private val threshold = float("Threshold", "Seconds without a server tick before warning", 2f, 1f, 10f)
    private val region =
        enum(
            "Region",
            REGIONS,
            REGION_AUTO,
            "Also warn when everything moving around you stops in the same instant while the server clock keeps ticking: " +
                "how a frozen area looks on a region-threaded server (Folia). A quiet area never sets it off. Auto watches " +
                "for it on Folia servers and on 2b2t",
        )

    private var text = ""

    override fun measure(tr: Font) {
        text = warning()
        element.w = if (text.isEmpty()) MIN_W else tr.fontWidth(text) + PAD * 2
        element.h = tr.lineHeight + PAD * 2
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        if (text.isEmpty()) return
        panel(context, theme)
        context.drawFontShadow(tr, text, element.x + PAD, element.y + PAD, WARN)
    }

    private fun warning(): String {
        if (mc.player == null) return ""
        val stall = if (ServerStats.hasData) ServerStats.secondsSinceLastTick else 0f
        if (stall >= threshold.value) return "Server not responding: %.1fs".format(stall)
        val frozen = if (watchesRegion()) ServerStats.secondsSinceRegionUpdate else 0f
        if (frozen >= threshold.value) return "Area not responding: %.1fs".format(frozen)
        return ""
    }

    private fun watchesRegion(): Boolean = when (region.value) {
        REGION_ON -> true
        REGION_OFF -> false
        else -> AntiCheatConfig.twoBeeTwoTee || mc.connection?.serverBrand()?.contains(FOLIA, ignoreCase = true) == true
    }

    private companion object {
        const val WARN = 0xFFFF5555.toInt()

        val REGIONS = listOf("Auto", "On", "Off")
        const val REGION_AUTO = 0
        const val REGION_ON = 1
        const val REGION_OFF = 2

        const val FOLIA = "folia"
    }
}
