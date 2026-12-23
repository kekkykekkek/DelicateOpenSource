package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.Binds
import dev.delicate.module.setting.visibleWhen

/** Narrows the field of view, and eases doing it. */
class Zoom :
    Module(
        name = "Zoom",
        description = "Eases the field of view in and out",
        category = Category.RENDER,
    ) {
    val level = float("Level", "How far in, as a divisor of the normal field of view", 3f, 1.1f, 12f)
    private val mode = enum("Mode", listOf("Toggle", "Hold"), 0, "Hold zooms only while the bind is held down")
    private val scroll = bool("Scroll", "The mouse wheel zooms further in or out while zoomed, instead of changing slot", true)
    private val sensitivity = bool("Sensitivity", "Slow the mouse down by the zoom factor, so aiming stays as precise as at normal view", true)
    private val cinematic = bool("Cinematic", "Use vanilla's smoothed camera while zoomed", false)
    val smooth = bool("Smooth", "Ease in and out instead of snapping", true)
    val speed =
        float("Speed", "How quickly the ease runs", 0.35f, 0.05f, 1f).visibleWhen { smooth.value }

    private var savedSmoothCamera: Boolean? = null

    /** The factor actually in force. */
    private var current = 1f
    private var lastNanos = 0L

    override fun onEnable() {
        lastNanos = System.nanoTime()
        if (cinematic.value) {
            savedSmoothCamera = mc.options.smoothCamera
            mc.options.smoothCamera = true
        }
    }

    override fun onDisable() {
        lastNanos = System.nanoTime()
        savedSmoothCamera?.let { mc.options.smoothCamera = it }
        savedSmoothCamera = null
    }

    /** Takes a wheel step while zoomed. Returns true when it was used, so the hotbar keeps its slot. */
    fun onScroll(amount: Double): Boolean {
        if (!enabled || !scroll.value || amount == 0.0 || mc.gui.screen() != null) return false
        val step = if (amount > 0) SCROLL_STEP else 1f / SCROLL_STEP
        level.value = (level.value * step).coerceIn(level.min, level.max)
        return true
    }

    /** What the mouse is multiplied by: the zoom actually in force, so the ease in slows it gradually. */
    fun sensitivityScale(): Double = if (sensitivity.value && current > 1f) 1.0 / current else 1.0

    override fun onReset(reason: ResetReason) {
        current = 1f
        lastNanos = 0L
    }

    /** Called from the camera every frame, on or off. */
    fun apply(vanillaFov: Float): Float {
        if (enabled && mode.value == 1 && !bindHeld()) disable()
        val target = if (enabled) level.value.coerceAtLeast(1f) else 1f

        if (!smooth.value) {
            current = target
            return vanillaFov / current
        }

        val now = System.nanoTime()
        if (lastNanos == 0L) lastNanos = now
        val elapsed = ((now - lastNanos) / 1_000_000_000.0).coerceIn(0.0, MAX_STEP_SECONDS)
        lastNanos = now

        val factor = 1.0 - Math.pow(1.0 - speed.value.toDouble(), elapsed * RATE)
        current += ((target - current) * factor).toFloat()

        if (Math.abs(target - current) < SETTLE) current = target

        return vanillaFov / current.coerceAtLeast(1f)
    }

    private fun bindHeld(): Boolean {
        val key = key
        if (!Binds.isValid(key)) return true
        return Binds.isDown(key)
    }

    private companion object {
        /** Each wheel notch multiplies or divides the zoom by this. */
        const val SCROLL_STEP = 1.15f

        /** Clamp on a single step, so a stutter or a breakpoint does not teleport the zoom. */
        const val MAX_STEP_SECONDS = 0.1

        /** Turns the 0..1 speed setting into a per-second rate. */
        const val RATE = 60.0

        const val SETTLE = 0.001f
    }
}
