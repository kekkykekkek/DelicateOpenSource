package dev.delicate.util.combat.crystal

import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.gui.font.drawFontShadowSans
import dev.delicate.gui.font.sansWidth
import dev.delicate.module.setting.ModColor
import dev.delicate.render.CameraState
import dev.delicate.render.draw
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.entity.MotionPrediction
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB

/** AutoCrystal's highlights: boxes on its latest placements that fade out with the damage each dealt, and its target's predicted path. */
class CrystalHighlights {
    private class Mark(
        val pos: BlockPos,
        val time: Long,
        val damage: Float,
    )

    private val mc: Minecraft get() = Minecraft.getInstance()
    private val marks = ArrayDeque<Mark>()
    private val pathPrediction = MotionPrediction()
    private val projected = FloatArray(2)
    private val drawColor = ModColor(0, 0, 0, 0)

    /** The base of the newest placement. */
    val lastPos: BlockPos? get() = marks.lastOrNull()?.pos

    fun add(
        pos: BlockPos,
        time: Long,
        damage: Float,
    ) {
        marks.addLast(Mark(pos, time, damage))
        if (marks.size > MAX_MARKS) marks.removeFirst()
    }

    fun clear() = marks.clear()

    /** The placement boxes, each faded over [fadeTime] seconds, or shown a moment at full strength when [fade] is off. */
    fun drawBoxes(
        event: RenderWorldEvent,
        fill: ModColor,
        outline: ModColor,
        lineWidth: Float,
        fade: Boolean,
        fadeTime: Float,
    ) {
        val now = System.currentTimeMillis()
        marks.removeAll { fadeOf(it, now, fade, fadeTime) <= 0f }
        if (marks.isEmpty()) return
        event.ctx.draw {
            for (mark in marks) {
                val strength = fadeOf(mark, now, fade, fadeTime)
                val box = AABB(mark.pos)
                if (fill.a > 0) filledBox(box, faded(fill, strength))
                if (outline.a > 0) outlineBox(box, faded(outline, strength), lineWidth)
            }
        }
    }

    /** Where [target] is expected to be over the next [ticks] ticks. */
    fun drawPath(
        event: RenderWorldEvent,
        target: LivingEntity?,
        ticks: Int,
        color: ModColor,
        width: Float,
    ) {
        if (target == null || target === mc.player) return
        event.ctx.draw {
            var x = target.x
            var y = target.y
            var z = target.z
            for (tick in 1..ticks) {
                EntityTracker.predictInto(target, tick, pathPrediction)
                line(x, y, z, pathPrediction.x, pathPrediction.y, pathPrediction.z, color, width)
                x = pathPrediction.x
                y = pathPrediction.y
                z = pathPrediction.z
            }
        }
    }

    /** The damage each placement dealt, written over its box. */
    fun drawDamage(
        event: RenderHudEvent,
        scale: Float,
        color: ModColor,
        fade: Boolean,
        fadeTime: Float,
    ) {
        if (marks.isEmpty() || !CameraState.valid) return
        val now = System.currentTimeMillis()
        val cam = CameraState.cameraPos
        val font = mc.font
        val pose = event.context.pose()
        for (mark in marks) {
            val alpha = (color.a * fadeOf(mark, now, fade, fadeTime)).toInt()
            // Text under a few alpha steps draws fully opaque on some drivers.
            if (alpha < MIN_TEXT_ALPHA) continue
            val visible =
                CameraState.project(
                    (mark.pos.x + 0.5 - cam.x).toFloat(),
                    (mark.pos.y + 0.5 - cam.y).toFloat(),
                    (mark.pos.z + 0.5 - cam.z).toFloat(),
                    mc.window.guiScaledWidth,
                    mc.window.guiScaledHeight,
                    projected,
                )
            if (!visible) continue
            val text = "%.2f".format(mark.damage)
            pose.pushMatrix()
            pose.translate(projected[0], projected[1])
            pose.scale(scale, scale)
            event.context.drawFontShadowSans(font, text, -font.sansWidth(text) / 2f, -font.lineHeight / 2f, (alpha shl 24) or (color.rgb))
            pose.popMatrix()
        }
    }

    /** [color] with its alpha scaled by [strength], in one reused instance so drawing doesn't allocate. */
    private fun faded(
        color: ModColor,
        strength: Float,
    ): ModColor {
        drawColor.r = color.r
        drawColor.g = color.g
        drawColor.b = color.b
        drawColor.a = (color.a * strength).toInt()
        return drawColor
    }

    private fun fadeOf(
        mark: Mark,
        now: Long,
        fade: Boolean,
        fadeTime: Float,
    ): Float {
        if (!fade) return if (now - mark.time < FIXED_MARK_MS) 1f else 0f
        val fadeMs = (fadeTime * 1000f).toLong().coerceAtLeast(1L)
        return (1f - (now - mark.time).toFloat() / fadeMs).coerceIn(0f, 1f)
    }

    private companion object {
        const val MIN_TEXT_ALPHA = 5
        const val MAX_MARKS = 32
        const val FIXED_MARK_MS = 400L
    }
}
