package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.render.Render2D
import dev.delicate.util.waypoint.WaypointManager
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.util.Mth
import kotlin.math.atan2
import kotlin.math.roundToInt

/** A heading strip: cardinal points, degree ticks, and your waypoints where they lie. */
class CompassPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "compass",
        displayName = "Compass",
        anchorH = HudEditor.HAnchor.CENTER,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 0,
        offsetY = 2,
        defaultOn = false,
    ) {
    private val width = int("Width", "How wide the strip is", 180, 80, 400)
    private val span = int("Span", "Degrees of heading the strip covers", 180, 60, 360)
    private val waypoints = bool("Waypoints", "Mark waypoints in this dimension, and their Nether or Overworld counterpart", true)
    private val degrees = bool("Degrees", "Show the exact heading under the centre", true)

    override fun measure(tr: Font) {
        element.w = width.value
        element.h = tr.lineHeight * (if (degrees.value) 2 else 1) + PAD * 2 + TICK
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        panel(context, theme)
        val player = mc.player ?: return
        val el = element
        val mid = el.x + el.w / 2
        val perDegree = el.w.toFloat() / span.value
        val half = span.value / 2f
        val yaw = player.yRot

        Render2D.pushScissor(context, el.x, el.y, el.x + el.w, el.y + el.h)

        // Minecraft's yaw: 0 faces south and grows clockwise, so north sits at 180.
        var bearing = 0
        while (bearing < 360) {
            val offset = Mth.wrapDegrees(bearing - yaw)
            if (offset in -half..half) {
                val x = mid + (offset * perDegree).roundToInt()
                val label = CARDINALS[bearing]
                if (label != null) {
                    val colour = if (bearing == 180) NORTH else theme.valueArgb
                    context.drawFontShadow(tr, label, x - tr.fontWidth(label) / 2, el.y + PAD + TICK, colour)
                    tick(context, x, el.y + PAD, TICK, 2f, colour)
                } else {
                    tick(context, x, el.y + PAD, TICK / 2, 1f, theme.labelArgb)
                }
            }
            bearing += 15
        }

        if (waypoints.value) {
            val viewer = WaypointManager.dimension()
            for (waypoint in WaypointManager.all()) {
                if (!waypoint.visible) continue
                val at = WaypointManager.renderPos(waypoint, viewer, opposite = true) ?: continue
                val toward = (Math.toDegrees(atan2(-(at.x - player.x), at.z - player.z))).toFloat()
                val offset = Mth.wrapDegrees(toward - yaw)
                if (offset !in -half..half) continue
                val x = mid + (offset * perDegree).roundToInt()
                Render2D.rect(context, x - 2, el.y + PAD - 1, x + 2, el.y + PAD + 3, 0xFF000000.toInt() or waypoint.color)
            }
        }

        tick(context, mid, el.y, PAD + TICK + 2, 2f, theme.accentArgb)
        if (degrees.value) {
            val text = "${Math.floorMod((yaw + 180f).roundToInt(), 360)}°"
            context.drawFontShadow(tr, text, mid - tr.fontWidth(text) / 2, el.y + PAD + TICK + tr.lineHeight, theme.labelArgb)
        }
        Render2D.popScissor(context)
    }

    /** A mark [px] screen pixels wide, centred on the unit at [x]. */
    private fun tick(
        context: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        h: Int,
        px: Float,
        argb: Int,
    ) {
        val w = Render2D.pixel(context) * px
        val cx = x + 0.5f
        Render2D.fill(context, cx - w / 2f, y.toFloat(), cx + w / 2f, (y + h).toFloat(), argb)
    }

    private companion object {
        const val TICK = 4
        val NORTH = 0xFFFF5555.toInt()

        /** Keyed by Minecraft yaw. */
        val CARDINALS = mapOf(180 to "N", 225 to "NE", 270 to "E", 315 to "SE", 0 to "S", 45 to "SW", 90 to "W", 135 to "NW")
    }
}
