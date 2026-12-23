package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle
import dev.delicate.render.CameraState
import dev.delicate.render.FrustumState
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.input.Keys
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.world.phys.AABB

/** Marks where sounds come from: a player eating, gearing up or pearling behind a wall gives themselves away. */
class SoundESP :
    Module(
        name = "SoundESP",
        description = "Marks where the sounds you hear come from, through walls",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    private val sounds =
        text(
            "Sounds",
            "Sound ids or parts of them to mark, separated by commas, e.g. eat, armor, pearl, step. Empty marks every sound",
            "",
        )
    private val ignoreOwn = bool("Ignore Own", "Skip sounds within a couple of blocks of you, which are mostly your own", true)
    private val range = int("Range", "Farthest a sound is marked, in blocks", 64, 8, 256)
    private val duration = float("Duration", "Seconds a mark stays up", 2f, 0.5f, 10f)
    private val labels = bool("Labels", "Name each sound beside its mark", true)
    private val labelRange = int("Label Range", "Farthest a mark is named", 32, 4, 256).visibleWhen { labels.value }
    private val color = color("Color", default = ModColor(255, 170, 60, 170))

    private class Mark(
        val x: Double,
        val y: Double,
        val z: Double,
        val name: String,
        var time: Long,
    )

    private val marks = ArrayDeque<Mark>()
    private val projected = FloatArray(2)

    private var parsedFrom: String? = null
    private var parts: List<String> = emptyList()

    override fun onEnable() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            expire()
            if (marks.isEmpty()) return@onEvent
            val now = System.currentTimeMillis()
            val colour = color.value
            val rgb = colour.rgb
            event.ctx.draw {
                for (mark in marks) {
                    val box = AABB(mark.x - HALF, mark.y - HALF, mark.z - HALF, mark.x + HALF, mark.y + HALF, mark.z + HALF)
                    if (!FrustumState.isVisible(box)) continue
                    BoxStyle.draw(this, box, rgb, colour.a / 255f * fade(mark, now))
                }
            }
        }

        onEvent<RenderHudEvent> { event ->
            if (!labels.value || marks.isEmpty() || !CameraState.valid) return@onEvent
            val self = mc.player ?: return@onEvent
            val font = mc.font
            val cam = CameraState.cameraPos
            val now = System.currentTimeMillis()
            val limitSq = labelRange.value.toDouble() * labelRange.value
            for (mark in marks) {
                if (self.distanceToSqr(mark.x, mark.y, mark.z) > limitSq) continue
                val visible =
                    CameraState.project(
                        (mark.x - cam.x).toFloat(),
                        (mark.y + LABEL_LIFT - cam.y).toFloat(),
                        (mark.z - cam.z).toFloat(),
                        mc.window.guiScaledWidth,
                        mc.window.guiScaledHeight,
                        projected,
                    )
                if (!visible) continue
                val alpha = (fade(mark, now) * 255f).toInt().coerceIn(MIN_ALPHA, 255)
                val text = mark.name
                event.context.drawFontShadow(font, text, (projected[0] - font.fontWidth(text) / 2f).toInt(), projected[1].toInt(), (alpha shl 24) or 0xFFFFFF)
            }
        }
    }

    override fun onDisable() = marks.clear()

    override fun onReset(reason: ResetReason) = marks.clear()

    /** Every sound the client plays passes here, from MixinSoundManager. Render thread. */
    fun onSound(sound: SoundInstance) {
        if (!enabled || sound.isRelative) return
        val self = mc.player ?: return
        val x = sound.x
        val y = sound.y
        val z = sound.z
        val distanceSq = self.distanceToSqr(x, y, z)
        if (distanceSq > range.value.toDouble() * range.value) return
        if (ignoreOwn.value && distanceSq < OWN_RADIUS * OWN_RADIUS) return

        val name = sound.identifier.toString().removePrefix("minecraft:")
        refresh()
        if (parts.isNotEmpty() && parts.none { it in name }) return

        val now = System.currentTimeMillis()
        // The same sound again on the same spot, a footstep or a pickaxe, keeps one mark alive.
        for (mark in marks) {
            if (mark.name == name && sq(mark.x - x) + sq(mark.y - y) + sq(mark.z - z) < MERGE_RADIUS * MERGE_RADIUS) {
                mark.time = now
                return
            }
        }
        if (marks.size >= MAX_MARKS) marks.removeFirst()
        marks.addLast(Mark(x, y, z, name, now))
    }

    private fun expire() {
        val lifeMs = (duration.value * 1000f).toLong()
        val now = System.currentTimeMillis()
        marks.removeAll { now - it.time > lifeMs }
    }

    private fun fade(
        mark: Mark,
        now: Long,
    ): Float {
        val lifeMs = (duration.value * 1000f).coerceAtLeast(1f)
        return (1f - (now - mark.time) / lifeMs).coerceIn(0f, 1f)
    }

    private fun refresh() {
        val raw = sounds.value
        if (raw == parsedFrom) return
        parsedFrom = raw
        parts = raw.split(',', ';').map { it.trim().lowercase().removePrefix("minecraft:") }.filter { it.isNotEmpty() }
    }

    private fun sq(value: Double): Double = value * value

    private companion object {
        const val HALF = 0.25
        const val LABEL_LIFT = 0.45
        const val OWN_RADIUS = 2.0
        const val MERGE_RADIUS = 1.0
        const val MAX_MARKS = 96
        const val MIN_ALPHA = 8
    }
}
