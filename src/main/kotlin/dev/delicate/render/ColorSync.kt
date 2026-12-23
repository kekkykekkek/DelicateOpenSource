package dev.delicate.render

import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.Colors
import dev.delicate.module.setting.ModColor

/** Where a colour setting takes its colour from. */
enum class ColorSource(
    val display: String,
) {
    /** The setting's own picker. What every colour did before there was a palette. */
    CUSTOM("Custom"),

    PRIMARY("Primary"),
    SECONDARY("Secondary"),
    ACCENT("Accent"),

    /** Friends, the same colour in every module that marks them out. */
    FRIEND("Friend"),

    /** The player you are fighting, the same colour in every module that marks them out. */
    TARGET("Target"),

    /** Players on your enemy list, the same colour in every module that marks them out. */
    ENEMY("Enemy"),

    /** The shared rainbow, so everything synced to it moves together. */
    RAINBOW("Rainbow"),

    /** The shared gradient, easing between the palette's two gradient ends. */
    GRADIENT("Gradient"),
    ;

    /** Whether the colour moves on its own, and so can be spread across things. */
    val animated: Boolean get() = this == RAINBOW || this == GRADIENT

    companion object {
        fun of(name: String): ColorSource = entries.firstOrNull { it.name == name } ?: CUSTOM
    }
}

/** One colour, read from many places. */
object ColorSync {
    private val colors: Colors? get() = ModuleManager.get<Colors>()

    private val ORIGIN = System.nanoTime()

    /** The instant the current frame is being drawn at. */
    private var frameNanos = ORIGIN

    private var cached = -1L

    /** Where the rainbow's hue is this frame, 0..1. */
    private var rainbowHue = 0f

    /** Where the gradient is in its there-and-back this frame, 0..1. */
    private var gradientCycle = 0.0

    /** Pins the clock for one frame. */
    fun beginFrame() {
        frameNanos = System.nanoTime()
    }

    /** Fallbacks for the window between registration and the module existing. */
    private val fallbackPrimary = ModColor(119, 68, 255, 255)
    private val fallbackSecondary = ModColor(60, 220, 200, 255)
    private val fallbackFriend = ModColor(85, 255, 120, 255)
    private val fallbackTarget = ModColor(255, 70, 70, 255)
    private val fallbackEnemy = ModColor(255, 110, 20, 255)

    /** Writes the colour [source] currently means into [into], keeping [alpha], and returns it. */
    fun resolve(
        source: ColorSource,
        alpha: Int,
        into: ModColor,
        phase: Double = 0.0,
    ): ModColor = resolveShifted(source, alpha, into, spreadTurns(phase))

    /**
     * As [resolve], but with the rainbow and gradient moved along by [turns] of a full sweep, for callers that choose
     * their own spacing.
     */
    fun resolveShifted(
        source: ColorSource,
        alpha: Int,
        into: ModColor,
        turns: Double,
    ): ModColor {
        val rgb =
            when (source) {
                ColorSource.CUSTOM -> return into.also { it.a = alpha }
                ColorSource.PRIMARY -> primary()
                ColorSource.SECONDARY -> secondary()
                ColorSource.ACCENT -> accent()
                ColorSource.FRIEND -> colors?.friend?.custom?.rgb ?: fallbackFriend.rgb
                ColorSource.TARGET -> colors?.target?.custom?.rgb ?: fallbackTarget.rgb
                ColorSource.ENEMY -> colors?.enemy?.custom?.rgb ?: fallbackEnemy.rgb
                ColorSource.RAINBOW -> rainbow(turns)
                ColorSource.GRADIENT -> gradient(turns)
            }

        into.r = (rgb shr 16) and 0xFF
        into.g = (rgb shr 8) and 0xFF
        into.b = rgb and 0xFF
        into.a = alpha
        return into
    }

    private fun primary(): Int = colors?.primary?.custom?.rgb ?: fallbackPrimary.rgb

    private fun secondary(): Int = colors?.secondary?.custom?.rgb ?: fallbackSecondary.rgb

    private fun accent(): Int = colors?.accentRgb() ?: fallbackPrimary.rgb

    /** How far [phase] moves the sweep, as a fraction of a full turn. Only the fraction: coordinates get large. */
    private fun spreadTurns(phase: Double): Double {
        if (phase == 0.0) return 0.0
        val degrees = colors?.spread?.value ?: 0f
        return (phase * degrees / 360.0) % 1.0
    }

    private fun rainbow(turns: Double): Int {
        refresh()
        val module = colors
        val hue = rainbowHue + (turns % 1.0).toFloat()
        return ColorMath.hsvToRgb(hue, module?.rainbowSaturation?.value ?: 0.85f, module?.rainbowBrightness?.value ?: 1f)
    }

    private fun gradient(turns: Double): Int {
        refresh()
        val module = colors
        val from = module?.gradientStart?.custom?.rgb ?: fallbackPrimary.rgb
        val to = module?.gradientEnd?.custom?.rgb ?: fallbackSecondary.rgb
        val cycle = (((gradientCycle + turns % 1.0) % 1.0) + 1.0) % 1.0
        // Out to the far end over the first half of the cycle and back over the second.
        val t = if (cycle <= 0.5) cycle * 2.0 else 2.0 - cycle * 2.0
        return lerpRgb(from, to, t.toFloat())
    }

    /** Moves both animated sources on, once per frame. */
    private fun refresh() {
        if (cached == frameNanos) return
        cached = frameNanos

        val module = colors
        val millis = (frameNanos - ORIGIN) / 1_000_000.0

        // Hue swept at a fixed rate in degrees per second.
        val speed = module?.rainbowSpeed?.value ?: 60f
        rainbowHue = ((millis * speed / 1000.0) % 360.0).toFloat() / 360f

        // One cycle is there and back, so two passes of Gradient Speed seconds.
        val seconds = (module?.gradientSpeed?.value ?: 4f).coerceAtLeast(0.1f)
        gradientCycle = (millis / 1000.0 / seconds / 2.0) % 1.0
    }

    private fun lerpRgb(
        from: Int,
        to: Int,
        t: Float,
    ): Int {
        val f = t.coerceIn(0f, 1f)
        val r = (((from shr 16) and 0xFF) + (((to shr 16) and 0xFF) - ((from shr 16) and 0xFF)) * f).toInt()
        val g = (((from shr 8) and 0xFF) + (((to shr 8) and 0xFF) - ((from shr 8) and 0xFF)) * f).toInt()
        val b = ((from and 0xFF) + ((to and 0xFF) - (from and 0xFF)) * f).toInt()
        return (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }
}
