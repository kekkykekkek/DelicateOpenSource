package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.BlockBreakingEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle
import dev.delicate.render.CameraState
import dev.delicate.render.ColorMath
import dev.delicate.render.FrustumState
import dev.delicate.render.Render2D
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import kotlin.math.roundToInt

class BreakESP :
    Module(
        name = "BreakESP",
        description = "Shows blocks being broken, with the break progress drawn into the box",
        category = Category.RENDER,
    ) {
    val showOwn = bool("Show Own", "Also show blocks you are breaking yourself", false)
    val range = int("Range", "Max distance to draw", 128, 8, 512)

    private val smooth = bool("Smooth", "Ease the progress between the server's ten steps instead of jumping", true)
    private val labels = bool("Labels", "Who is breaking the block, and how far along", true)
    private val labelScale = float("Label Scale", "Label size", 0.8f, 0.4f, 1.6f).visibleWhen { labels.value }

    val startColor = color("Start Color", default = ModColor(r = 255, g = 0, b = 0, a = 180))
    val endColor = color("End Color", default = ModColor(r = 0, g = 255, b = 0, a = 180))

    private class Breaking(
        var pos: BlockPos,
        var stage: Int,
        var lastTick: Long,
    ) {
        /** Progress as drawn, eased toward the stage the server last reported. */
        var shown = 0f
        var lastNanos = 0L
    }

    private val projected = FloatArray(2)

    private val active = Int2ObjectOpenHashMap<Breaking>()

    /** Reused so the per-frame colour ramp does not allocate. */
    private val scratch = ModColor()

    private var tickCounter = 0L

    override fun onEnable() {
        active.clear()
        tickCounter = 0L

        onEvent<BlockBreakingEvent> { event ->
            // Anything outside 0..9 means the break finished or was cancelled.
            if (event.stage < 0 || event.stage >= STAGES) {
                active.remove(event.entityId)
                return@onEvent
            }

            if (!showOwn.value && event.entityId == mc.player?.id) return@onEvent

            val existing = active.get(event.entityId)
            if (existing == null) {
                active.put(event.entityId, Breaking(event.pos.immutable(), event.stage, tickCounter))
            } else {
                // A new block starts from nothing rather than easing down from the last one.
                if (existing.pos != event.pos) existing.shown = 0f
                existing.pos = event.pos.immutable()
                existing.stage = event.stage
                existing.lastTick = tickCounter
            }
        }

        onEvent<TickEvent> {
            tickCounter++

            if (active.isEmpty()) return@onEvent

            val iterator = active.values.iterator()
            while (iterator.hasNext()) {
                if (tickCounter - iterator.next().lastTick > STALE_TICKS) iterator.remove()
            }
        }

        onEvent<RenderHudEvent> { event -> drawLabels(event.context) }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            if (active.isEmpty()) return@onEvent

            val player = mc.player ?: return@onEvent
            val rangeSq = range.value.toDouble() * range.value.toDouble()

            event.ctx.draw {
                for (breaking in active.values) {
                    val pos = breaking.pos
                    if (player.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) > rangeSq) continue

                    val box = AABB(pos)
                    if (!FrustumState.isVisible(box)) continue

                    val progress = shownProgress(breaking)
                    rampTo(progress)

                    val rgb = scratch.rgb
                    val strength = scratch.a / 255f
                    BoxStyle.draw(this, box, rgb, strength)

                    val shrink = 0.02 + (progress * 0.35)
                    BoxStyle.draw(
                        this,
                        AABB(
                            box.minX + shrink,
                            box.minY + shrink,
                            box.minZ + shrink,
                            box.maxX - shrink,
                            box.maxY - shrink,
                            box.maxZ - shrink,
                        ),
                        rgb,
                        strength,
                        BoxStyle.Shape.OUTLINE,
                    )
                }
            }
        }
    }

    /** Eases toward the reported stage at a rate that settles in about a tenth of a second. */
    private fun shownProgress(breaking: Breaking): Float {
        val target = progressOf(breaking.stage)
        if (!smooth.value) return target.also { breaking.shown = it }
        val now = System.nanoTime()
        val elapsed = if (breaking.lastNanos == 0L) 1.0 else ((now - breaking.lastNanos) / 1.0e9).coerceIn(0.0, 0.25)
        breaking.lastNanos = now
        val factor = (1.0 - Math.pow(0.001, elapsed * 3.0)).toFloat()
        breaking.shown += (target - breaking.shown) * factor
        return breaking.shown.coerceIn(0f, 1f)
    }

    private fun drawLabels(context: GuiGraphicsExtractor) {
        if (!labels.value || active.isEmpty() || !CameraState.valid) return
        val level = mc.level ?: return
        val camPos = CameraState.cameraPos
        val font = mc.font
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val rangeSq = range.value.toDouble() * range.value

        for (entry in active.int2ObjectEntrySet()) {
            val breaking = entry.value
            val pos = breaking.pos
            val distSq = camPos.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)
            if (distSq > rangeSq || !FrustumState.isVisible(AABB(pos))) continue
            val onScreen =
                CameraState.project(
                    (pos.x + 0.5 - camPos.x).toFloat(),
                    (pos.y + 1.2 - camPos.y).toFloat(),
                    (pos.z + 0.5 - camPos.z).toFloat(),
                    screenW,
                    screenH,
                    projected,
                )
            if (!onScreen) continue

            val who = level.getEntity(entry.intKey)?.name?.string ?: "?"
            val text = "$who ${(breaking.shown * 100).roundToInt()}%"
            val width = font.fontWidth(text)
            val alpha = (255 * BoxStyle.fade(distSq, rangeSq)).roundToInt().coerceIn(0, 255)
            if (alpha < 8) continue
            rampTo(breaking.shown)

            val pose = context.pose()
            pose.pushMatrix()
            pose.translate(projected[0], projected[1])
            pose.scale(labelScale.value, labelScale.value)
            Render2D.roundedRect(context, -width / 2 - 3, -font.lineHeight - 2, width / 2 + 3, 1, 3, (alpha * 0.55f).roundToInt() shl 24)
            context.drawFontShadow(font, text, -width / 2, -font.lineHeight, (alpha shl 24) or (scratch.rgb))
            pose.popMatrix()
        }
    }

    /** Stage 0 has already started the break, so the ramp runs 1/10 .. 10/10. */
    private fun progressOf(stage: Int): Float = ((stage + 1).toFloat() / STAGES).coerceIn(0f, 1f)

    private fun rampTo(progress: Float) {
        val from = startColor.value
        val to = endColor.value

        scratch.r = ColorMath.channel(from.r, to.r, progress)
        scratch.g = ColorMath.channel(from.g, to.g, progress)
        scratch.b = ColorMath.channel(from.b, to.b, progress)
        scratch.a = ColorMath.channel(from.a, to.a, progress)
    }

    override fun onDisable() {
        active.clear()
    }

    override fun onReset(reason: ResetReason) {
        active.clear()
        tickCounter = 0L
    }

    private companion object {
        const val STAGES = 10

        /** Ticks without an update before an entry is assumed abandoned. */
        const val STALE_TICKS = 60L
    }
}
