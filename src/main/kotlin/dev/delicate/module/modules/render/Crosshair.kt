package dev.delicate.module.modules.render

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.Render2D
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.GameType
import kotlin.math.roundToInt

/** Replaces the crosshair with one drawn to your measurements. */
class Crosshair :
    Module(
        name = "Crosshair",
        description = "A custom crosshair with gap, outline, dynamic spread and a cooldown bar",
        category = Category.RENDER,
    ) {
    private val mode = enum("Mode", listOf("Cross", "Dot", "Cross + Dot", "T"), 0, "Shape of the crosshair")
    private val length = int("Length", "Length of each arm", 4, 1, 12).visibleWhen { mode.value != 1 }
    private val thickness = int("Thickness", "Width of the lines", 1, 1, 4)
    private val gap = int("Gap", "Space between the centre and each arm", 2, 0, 10).visibleWhen { mode.value != 1 }
    private val dynamic = bool("Dynamic", "Open the gap while you move, fall or recharge", true).visibleWhen { mode.value != 1 }
    private val dynamicGap = int("Dynamic Gap", "How far the arms open at most", 3, 1, 10).visibleWhen { dynamic.value && mode.value != 1 }
    private val outline = bool("Outline", "Draw a dark border around each line", true)
    private val color = color("Color", default = ModColor(255, 255, 255, 255))
    private val targetColor =
        bool("Target Color", "Change colour while the crosshair is on a living entity", true)
    private val onTargetColor = color("On Target", default = ModColor(255, 85, 85, 255)).visibleWhen { targetColor.value }
    private val cooldown = bool("Cooldown Bar", "Show the attack recharge as a bar under the crosshair", true)

    /** Smoothed gap growth, so the arms slide rather than snap. */
    private var spread = 0f

    /** Returns true when it drew, so vanilla's is skipped. */
    fun draw(context: GuiGraphicsExtractor): Boolean {
        if (!enabled) return false
        val player = mc.player ?: return false
        if (!mc.options.cameraType.isFirstPerson) return true
        if (mc.gameMode?.playerMode == GameType.SPECTATOR) return false

        context.nextStratum()
        val cx = context.guiWidth() / 2
        val cy = context.guiHeight() / 2

        val onTarget = targetColor.value && mc.crosshairPickEntity is LivingEntity
        val argb = if (onTarget) onTargetColor.value.argb else color.value.argb
        val t = thickness.value
        val half = t / 2

        val want =
            if (!dynamic.value) {
                0f
            } else {
                val moving = player.deltaMovement.horizontalDistanceSqr() > 0.0025
                val air = !player.onGround()
                val charge = 1f - player.getAttackStrengthScale(0f)
                (if (moving) 0.5f else 0f) + (if (air) 0.5f else 0f) + charge * 0.6f
            }.coerceIn(0f, 1f)
        spread += (want - spread) * 0.25f
        val g = gap.value + (spread * dynamicGap.value).roundToInt()
        val len = length.value

        val m = mode.value
        if (m == 0 || m == 2 || m == 3) {
            // Left, right, down, and up unless it is a T.
            bar(context, cx - g - len, cy - half, cx - g, cy - half + t, argb)
            bar(context, cx + g + 1, cy - half, cx + g + 1 + len, cy - half + t, argb)
            bar(context, cx - half, cy + g + 1, cx - half + t, cy + g + 1 + len, argb)
            if (m != 3) bar(context, cx - half, cy - g - len, cx - half + t, cy - g, argb)
        }
        if (m == 1 || m == 2) bar(context, cx - half, cy - half, cx - half + t, cy - half + t, argb)

        if (cooldown.value) {
            val charge = player.getAttackStrengthScale(0f)
            if (charge < 1f) {
                val w = 16
                val y = cy + g + len + 4
                bar(context, cx - w / 2, y, cx + w / 2, y + 2, 0x80000000.toInt())
                val filled = (w * charge).roundToInt()
                if (filled > 0) Render2D.rect(context, cx - w / 2, y, cx - w / 2 + filled, y + 2, argb)
            }
        }
        return true
    }

    private fun bar(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        argb: Int,
    ) {
        if (outline.value) Render2D.rect(context, x1 - 1, y1 - 1, x2 + 1, y2 + 1, OUTLINE)
        Render2D.rect(context, x1, y1, x2, y2, argb)
    }

    private companion object {
        const val OUTLINE = 0xC0000000.toInt()
    }
}
