package dev.delicate.util.world.basefinder

import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.render.BoxStyle
import dev.delicate.render.CameraState
import dev.delicate.render.FrustumState
import dev.delicate.render.LabelLayout
import dev.delicate.render.Render2D
import dev.delicate.render.draw
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.phys.AABB
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** An area as drawn: its box, its colour and the start of its label, rebuilt only when the area changes. */
class ShownArea(
    val area: Area,
    val box: AABB,
    val rgb: Int,
    val label: String,
) {
    var distanceSq = 0.0
    var screenX = 0f
    var screenY = 0f
    var labelMetres = -1
    var text = ""
}

/** Boxes round the bases in the world and their labels on screen, nearest labels first, none overlapping. */
class BaseRender {
    private val layout = LabelLayout()
    private val projected = FloatArray(2)
    private val labelled = ArrayList<ShownArea>()
    private val placed = ArrayList<ShownArea>()

    fun boxes(
        event: RenderWorldEvent,
        shown: List<ShownArea>,
        range: Double,
    ) {
        if (shown.isEmpty()) return
        val camPos = event.ctx.gameRenderer().mainCamera().position()
        val rangeSq = range * range
        event.ctx.draw {
            for (entry in shown) {
                val distanceSq = entry.box.center.distanceToSqr(camPos)
                if (distanceSq > rangeSq) continue
                if (!FrustumState.isVisible(entry.box)) continue
                // Far boxes fade less than storage does: a base 400 blocks off is still worth seeing.
                val strength = 0.35f + 0.65f * BoxStyle.fade(distanceSq, rangeSq)
                BoxStyle.draw(this, entry.box, entry.rgb, strength)
            }
        }
    }

    fun labels(
        context: GuiGraphicsExtractor,
        shown: List<ShownArea>,
        range: Double,
        scale: Float,
    ) {
        if (shown.isEmpty() || !CameraState.valid) return
        val mc = Minecraft.getInstance()
        val camPos = CameraState.cameraPos
        val font = mc.font
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val rangeSq = range * range

        labelled.clear()
        for (entry in shown) {
            val distanceSq = entry.box.center.distanceToSqr(camPos)
            if (distanceSq > rangeSq) continue
            entry.distanceSq = distanceSq
            labelled.add(entry)
        }
        labelled.sortBy { it.distanceSq }

        layout.clear()
        placed.clear()
        for (entry in labelled) {
            if (placed.size >= MAX_LABELS) break
            val center = entry.box.center
            val onScreen =
                CameraState.project(
                    (center.x - camPos.x).toFloat(),
                    (entry.box.maxY + 0.5 - camPos.y).toFloat(),
                    (center.z - camPos.z).toFloat(),
                    screenW,
                    screenH,
                    projected,
                )
            if (!onScreen) continue
            val metres = sqrt(entry.distanceSq).roundToInt()
            if (metres != entry.labelMetres) {
                entry.labelMetres = metres
                entry.text = "${entry.label}  ${metres}m"
            }
            val half = (font.fontWidth(entry.text) / 2 + PAD) * scale
            val x = projected[0]
            val y = projected[1]
            if (!layout.claim(x - half, y - (font.lineHeight + PAD) * scale, x + half, y + scale)) continue
            entry.screenX = x
            entry.screenY = y
            placed.add(entry)
        }

        for (index in placed.indices.reversed()) {
            val entry = placed[index]
            val width = font.fontWidth(entry.text)
            val pose = context.pose()
            pose.pushMatrix()
            pose.translate(entry.screenX, entry.screenY)
            pose.scale(scale, scale)
            Render2D.roundedRect(context, -width / 2 - PAD, -font.lineHeight - 2, width / 2 + PAD, 1, 3, 0x8C000000.toInt())
            context.drawFontShadow(font, entry.text, -width / 2, -font.lineHeight, (0xFF shl 24) or entry.rgb)
            pose.popMatrix()
        }
    }

    private companion object {
        const val PAD = 3
        const val MAX_LABELS = 24
    }
}
