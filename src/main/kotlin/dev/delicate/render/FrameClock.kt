package dev.delicate.render

import kotlin.math.exp

/** Per-frame delta for exponential ("lerp towards target") animations. */
class FrameClock(
    private val maxFrameSeconds: Float = 0.1f,
) {
    private var lastNanos = 0L

    /** Seconds since the previous [tick], clamped. Zero on the first frame. */
    var delta = 0f
        private set

    fun tick() {
        val now = System.nanoTime()
        delta =
            if (lastNanos == 0L) {
                0f
            } else {
                ((now - lastNanos) / 1.0e9).toFloat().coerceIn(0f, maxFrameSeconds)
            }
        lastNanos = now
    }

    /** Drops the accumulated time so a reopened screen does not jump on its first frame. */
    fun reset() {
        lastNanos = 0L
        delta = 0f
    }

    fun factor(rate: Float): Float = 1f - exp(-rate * delta)

    fun approach(
        current: Float,
        target: Float,
        rate: Float,
    ): Float = current + (target - current) * factor(rate)
}
