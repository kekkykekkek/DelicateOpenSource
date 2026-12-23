package dev.delicate.gui.kit

import com.mojang.blaze3d.platform.cursor.CursorType
import com.mojang.blaze3d.platform.cursor.CursorTypes
import dev.delicate.render.FrameClock
import kotlin.math.abs

/** Eased values keyed by whatever they animate, for menus that don't keep a field per hover. */
object Anim {
    private val clock = FrameClock()
    private val values = HashMap<Any, Float>()
    private val seen = HashMap<Any, Long>()
    private var frame = 0L

    /** Rate that settles in about a tenth of a second. */
    const val FAST = 22f
    const val NORMAL = 15f
    const val SLOW = 9f

    /** Advances the clock. Called once at the start of every frame by the screen being drawn. */
    fun frame() {
        clock.tick()
        frame++
        // Keys of things no longer drawn would otherwise pile up.
        if (frame % PRUNE_EVERY == 0L) {
            val stale = seen.filterValues { frame - it > PRUNE_EVERY }.keys
            stale.forEach {
                values.remove(it)
                seen.remove(it)
            }
        }
    }

    /** Drops the time since the last frame, so a screen reopened later does not jump. */
    fun reset() = clock.reset()

    fun value(
        key: Any,
        target: Float,
        rate: Float = NORMAL,
    ): Float {
        val current = values[key] ?: target
        val next = if (abs(target - current) < 0.002f) target else clock.approach(current, target, rate)
        values[key] = next
        seen[key] = frame
        return next
    }

    fun set(
        key: Any,
        value: Float,
    ) {
        values[key] = value
        seen[key] = frame
    }

    fun bool(
        key: Any,
        on: Boolean,
        rate: Float = NORMAL,
    ): Float = value(key, if (on) 1f else 0f, rate)

    private const val PRUNE_EVERY = 600L
}

/** Mouse cursors beyond vanilla's set: the diagonal resize arrows, made on first use. */
object Cursors {
    val RESIZE_NS: CursorType get() = CursorTypes.RESIZE_NS
    val RESIZE_EW: CursorType get() = CursorTypes.RESIZE_EW
    val MOVE: CursorType get() = CursorTypes.RESIZE_ALL
    val HAND: CursorType get() = CursorTypes.POINTING_HAND
    val TEXT: CursorType get() = CursorTypes.IBEAM

    // GLFW_RESIZE_NWSE_CURSOR and GLFW_RESIZE_NESW_CURSOR; a platform without them falls back to the four-way arrow.
    val RESIZE_NWSE: CursorType by lazy { CursorType.createStandardCursor(GLFW_NWSE_RESIZE, "resize_nwse", CursorTypes.RESIZE_ALL) }
    val RESIZE_NESW: CursorType by lazy { CursorType.createStandardCursor(GLFW_NESW_RESIZE, "resize_nesw", CursorTypes.RESIZE_ALL) }

    private const val GLFW_NWSE_RESIZE = 0x36007
    private const val GLFW_NESW_RESIZE = 0x36008
}
