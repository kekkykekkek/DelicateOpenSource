package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.AttackEvent
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.Render2D
import dev.delicate.util.input.Keys
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.LivingEntity
import kotlin.math.abs
import kotlin.math.roundToInt

/** Tells you the hit landed, and what it was worth. */
class Hitmarker :
    Module(
        name = "Hitmarker",
        description = "Marks hits that actually landed, with the damage they did",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val marker = bool("Marker", "Draw the cross at the crosshair", true)
    val size = float("Size", "How far the arms reach", 6f, 2f, 20f).visibleWhen { marker.value }
    val thickness = int("Thickness", "Arm thickness in pixels", 2, 1, 5).visibleWhen { marker.value }
    val gap = float("Gap", "Space left open at the centre", 3f, 0f, 10f).visibleWhen { marker.value }
    val grow = bool("Grow", "Let a bigger hit draw a bigger mark", true).visibleWhen { marker.value }

    val numbers = bool("Numbers", "Float the damage above the crosshair", true)
    val numberScale = float("Number Scale", "Damage text size", 1f, 0.5f, 2f).visibleWhen { numbers.value }
    val rise = float("Rise", "How far the number floats up", 18f, 0f, 60f).visibleWhen { numbers.value }

    val duration = int("Duration", "Milliseconds a mark stays up", 450, 100, 2000)

    val sound = enum("Sound", SOUNDS, SOUND_CLICK, "What a confirmed hit sounds like")
    val volume = float("Volume", "How loud", 0.6f, 0.05f, 1f).visibleWhen { sound.value != SOUND_OFF }
    val pitchByDamage =
        bool("Pitch By Damage", "Raise the pitch with the size of the hit", true)
            .visibleWhen { sound.value != SOUND_OFF }

    val markerColor = color("Marker Color", default = ModColor(255, 255, 255, 235))
    val killColor = color("Kill Color", default = ModColor(255, 90, 90, 255))

    /** An attack that has been sent but whose damage has not shown up yet. */
    private class Pending(
        val target: LivingEntity,
        val before: Float,
        var ticks: Int,
    )

    private class Mark(
        val damage: Float,
        val kill: Boolean,
        val at: Long,
    )

    private val pending = ArrayList<Pending>(4)
    private val marks = ArrayList<Mark>(8)

    override fun onEnable() {
        pending.clear()
        marks.clear()

        onEvent<AttackEvent> { event ->
            val target = event.target as? LivingEntity ?: return@onEvent
            pending.add(Pending(target, target.health + target.absorptionAmount, 0))
        }

        onEvent<ClientTickEvent> { settle() }

        onEvent<RenderHudEvent> { event -> draw(event.context) }
    }

    override fun onDisable() = clear()

    override fun onReset(reason: ResetReason) = clear()

    private fun clear() {
        pending.clear()
        marks.clear()
    }

    /** Turns sent attacks into confirmed hits. */
    private fun settle() {
        var i = 0
        while (i < pending.size) {
            val entry = pending[i]
            entry.ticks++

            val target = entry.target
            val now = target.health + target.absorptionAmount
            val dealt = entry.before - now

            when {
                target.isDeadOrDying -> {
                    add(entry.before.coerceAtLeast(0f), kill = true)
                    pending.removeAt(i)
                }

                // Unloaded or despawned with health left: the outcome is unknown, not a kill.
                target.isRemoved -> pending.removeAt(i)

                dealt > MIN_DAMAGE -> {
                    add(dealt, kill = false)
                    pending.removeAt(i)
                }

                entry.ticks > WINDOW_TICKS -> pending.removeAt(i)

                else -> i++
            }
        }
    }

    private fun add(
        damage: Float,
        kill: Boolean,
    ) {
        marks.add(Mark(damage, kill, System.currentTimeMillis()))
        play(damage)
    }

    private fun play(damage: Float) {
        if (sound.value == SOUND_OFF) return
        val player = mc.player ?: return

        // A harder hit rings higher, so the sound carries the same reading the number does.
        val pitch = if (!pitchByDamage.value) 1f else (0.8f + (damage / PITCH_SPAN).coerceIn(0f, 1f) * 0.8f)

        when (sound.value) {
            SOUND_CLICK -> player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), volume.value, pitch)
            SOUND_DING -> player.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, volume.value, pitch)
            else -> player.playSound(SoundEvents.PLAYER_ATTACK_CRIT, volume.value, pitch)
        }
    }

    private fun draw(context: GuiGraphicsExtractor) {
        if (marks.isEmpty()) return

        val now = System.currentTimeMillis()
        val life = duration.value.toLong()
        marks.removeAll { now - it.at > life }
        if (marks.isEmpty()) return

        val font = mc.font
        val cx = mc.window.guiScaledWidth / 2f
        val cy = mc.window.guiScaledHeight / 2f

        for (mark in marks) {
            val age = (now - mark.at).toFloat() / life
            val fade = (1f - age).coerceIn(0f, 1f)
            if (fade <= 0.02f) continue

            val argb = if (mark.kill) killColor.value.argb else markerColor.value.argb
            val tint = Render2D.scaleAlpha(argb, fade)

            if (marker.value) drawCross(context, cx, cy, mark, age, tint)
            if (numbers.value) drawNumber(context, font, cx, cy, mark, age, tint)
        }
    }

    /** The cross expands as it fades, which is what makes it read as an impact rather than a static overlay. */
    private fun drawCross(
        context: GuiGraphicsExtractor,
        cx: Float,
        cy: Float,
        mark: Mark,
        age: Float,
        tint: Int,
    ) {
        val weight = if (!grow.value) 1f else 1f + (mark.damage / DAMAGE_SPAN).coerceIn(0f, 1f)
        val reach = size.value * weight * (1f + age * EXPAND)
        val inner = gap.value * weight
        val half = thickness.value / 2f

        for (sx in intArrayOf(-1, 1)) {
            for (sy in intArrayOf(-1, 1)) {
                var step = inner
                while (step < reach) {
                    val x = cx + sx * step
                    val y = cy + sy * step
                    Render2D.rect(
                        context,
                        (x - half).roundToInt(),
                        (y - half).roundToInt(),
                        (x + half).roundToInt().coerceAtLeast((x - half).roundToInt() + 1),
                        (y + half).roundToInt().coerceAtLeast((y - half).roundToInt() + 1),
                        tint,
                    )
                    step += STEP
                }
            }
        }
    }

    private fun drawNumber(
        context: GuiGraphicsExtractor,
        font: Font,
        cx: Float,
        cy: Float,
        mark: Mark,
        age: Float,
        tint: Int,
    ) {
        val text = oneDecimal(mark.damage)
        val scale = numberScale.value * if (mark.kill) 1.25f else 1f
        val width = font.fontWidth(text) * scale

        val pose = context.pose()
        pose.pushMatrix()
        pose.translate(cx - width / 2f, cy - NUMBER_OFFSET - rise.value * age)
        pose.scale(scale, scale)
        context.drawFontShadow(font, text, 0, 0, tint)
        pose.popMatrix()
    }

    private fun oneDecimal(value: Float): String {
        val scaled = (abs(value) * 10f).roundToInt()
        return "${scaled / 10}.${scaled % 10}"
    }

    private companion object {
        val SOUNDS = listOf("Off", "Click", "Ding", "Crit")
        const val SOUND_OFF = 0
        const val SOUND_CLICK = 1
        const val SOUND_DING = 2

        /** Below this a "hit" is regen noise or a rounding artefact, not a hit. */
        const val MIN_DAMAGE = 0.05f

        /** Ticks an attack waits to be answered before it is written off as a miss. */
        const val WINDOW_TICKS = 8

        /** Damage that counts as a full-size mark and a full-pitch ring. */
        const val DAMAGE_SPAN = 12f
        const val PITCH_SPAN = 16f

        const val EXPAND = 0.45f
        const val STEP = 1.0f
        const val NUMBER_OFFSET = 16f
    }
}
