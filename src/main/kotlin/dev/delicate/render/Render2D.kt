package dev.delicate.render

import dev.delicate.DelicateMod
import dev.delicate.config.GlobalSettings
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.world.entity.LivingEntity
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Anti-aliased 2D primitives built on top of [GuiGraphicsExtractor.fill]. */
object Render2D {
    const val CORNER_TL = 1
    const val CORNER_TR = 2
    const val CORNER_BR = 4
    const val CORNER_BL = 8

    const val CORNERS_NONE = 0
    const val CORNERS_ALL = CORNER_TL or CORNER_TR or CORNER_BR or CORNER_BL
    const val CORNERS_TOP = CORNER_TL or CORNER_TR
    const val CORNERS_BOTTOM = CORNER_BL or CORNER_BR
    const val CORNERS_LEFT = CORNER_TL or CORNER_BL
    const val CORNERS_RIGHT = CORNER_TR or CORNER_BR

    /** Corner tables are pre-computed per radius, so radii have to stay bounded. */
    private const val MAX_RADIUS = 64

    /** Below this a coverage sliver is invisible and only costs a draw call. */
    private const val MIN_COVERAGE = 1f / 255f

    private val insetTables = arrayOfNulls<FloatArray>(MAX_RADIUS + 1)

    private val QUARTER_TURN = (-Math.PI / 2.0).toFloat()

    fun pushScissor(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
    ) {
        context.enableScissor(x1, y1, x2, y2)
    }

    fun popScissor(context: GuiGraphicsExtractor) {
        context.disableScissor()
    }

    /** The clip a custom render state has to be submitted under, read from vanilla's own stack. */
    private fun scissor(context: GuiGraphicsExtractor): ScreenRectangle? = context.scissorStack.peek()

    /** Runs [block] with every quad it draws going out as a single GUI element. */
    inline fun <T> batch(block: () -> T): T {
        RoundedCorners.begin()
        try {
            return block()
        } finally {
            RoundedCorners.end()
        }
    }

    /** True when corners should be rasterised on the GPU rather than by scanline. */
    private fun smooth(): Boolean = GlobalSettings.smoothCorners && RoundedCorners.available

    /** Straight geometry takes the batched pipeline whenever it exists, whatever the corner setting. */
    private fun flat(): Boolean = RoundedCorners.available

    /** A flat rectangle. */
    fun rect(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        color: Int,
    ) {
        if (x2 <= x1 || y2 <= y1 || alphaOf(color) == 0) return
        if (flat()) {
            RoundedCorners.quad(context, x1, y1, x2, y2, 0f, 0f, 0f, 0f, color, color, color, color, 0f, scissor(context))
        } else {
            context.fill(x1, y1, x2, y2, color)
        }
    }

    /** Vertical gradient. */
    fun gradientV(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        top: Int,
        bottom: Int,
    ) {
        if (x2 <= x1 || y2 <= y1) return
        if (alphaOf(top) == 0 && alphaOf(bottom) == 0) return
        if (flat()) {
            RoundedCorners.quad(context, x1, y1, x2, y2, 0f, 0f, 0f, 0f, top, top, bottom, bottom, 0f, scissor(context))
        } else {
            context.fillGradient(x1, y1, x2, y2, top, bottom)
        }
    }

    /** Horizontal gradient. */
    fun gradientH(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        left: Int,
        right: Int,
    ) {
        if (x2 <= x1 || y2 <= y1) return
        if (alphaOf(left) == 0 && alphaOf(right) == 0) return
        if (flat()) {
            RoundedCorners.quad(context, x1, y1, x2, y2, 0f, 0f, 0f, 0f, left, right, right, left, 0f, scissor(context))
            return
        }
        val mat = context.pose()
        mat.pushMatrix()
        // Local (lx, ly) maps to screen (x1 + ly, y2 - lx), so local +y runs left to right.
        mat.translate(x1.toFloat(), y2.toFloat())
        mat.rotate(QUARTER_TURN)
        context.fillGradient(0, 0, y2 - y1, x2 - x1, left, right)
        mat.popMatrix()
    }

    private fun gpuArc(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        u1: Float,
        v1: Float,
        u2: Float,
        v2: Float,
        top: Int,
        bottom: Int,
        innerRatio: Float,
    ) {
        RoundedCorners.quad(context, x1, y1, x2, y2, u1, v1, u2, v2, top, top, bottom, bottom, innerRatio, scissor(context))
    }

    /** Rounded rect as three straight bands plus one quad per rounded corner. */
    private fun gpuRounded(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        r: Int,
        top: Int,
        bottom: Int,
        corners: Int,
    ) {
        batch { gpuRoundedQuads(context, x1, y1, x2, y2, r, top, bottom, corners) }
    }

    private fun gpuRoundedQuads(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        r: Int,
        top: Int,
        bottom: Int,
        corners: Int,
    ) {
        val h = (y2 - y1).toFloat()
        fun at(y: Int) = if (top == bottom) top else lerpArgb(top, bottom, (y - y1) / h)

        val lt = if (corners and CORNER_TL != 0) r else 0
        val rt = if (corners and CORNER_TR != 0) r else 0
        val lb = if (corners and CORNER_BL != 0) r else 0
        val rb = if (corners and CORNER_BR != 0) r else 0

        gradientV(context, x1 + lt, y1, x2 - rt, y1 + r, at(y1), at(y1 + r))
        gradientV(context, x1, y1 + r, x2, y2 - r, at(y1 + r), at(y2 - r))
        gradientV(context, x1 + lb, y2 - r, x2 - rb, y2, at(y2 - r), at(y2))

        if (lt > 0) gpuArc(context, x1, y1, x1 + r, y1 + r, -1f, -1f, 0f, 0f, at(y1), at(y1 + r), 0f)
        if (rt > 0) gpuArc(context, x2 - r, y1, x2, y1 + r, 0f, -1f, 1f, 0f, at(y1), at(y1 + r), 0f)
        if (lb > 0) gpuArc(context, x1, y2 - r, x1 + r, y2, -1f, 0f, 0f, 1f, at(y2 - r), at(y2), 0f)
        if (rb > 0) gpuArc(context, x2 - r, y2 - r, x2, y2, 0f, 0f, 1f, 1f, at(y2 - r), at(y2), 0f)
    }

    /** Hollow counterpart of [gpuRounded]; the arcs become rings via the inner radius. */
    private fun gpuOutline(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        r: Int,
        t: Int,
        color: Int,
        corners: Int,
    ) {
        batch { gpuOutlineQuads(context, x1, y1, x2, y2, r, t, color, corners) }
    }

    private fun gpuOutlineQuads(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        r: Int,
        t: Int,
        color: Int,
        corners: Int,
    ) {
        val inner = (r - t).toFloat() / r

        val lt = if (corners and CORNER_TL != 0) r else 0
        val rt = if (corners and CORNER_TR != 0) r else 0
        val lb = if (corners and CORNER_BL != 0) r else 0
        val rb = if (corners and CORNER_BR != 0) r else 0

        rect(context, x1 + lt, y1, x2 - rt, y1 + t, color)
        rect(context, x1 + lb, y2 - t, x2 - rb, y2, color)
        rect(context, x1, y1 + maxOf(lt, t), x1 + t, y2 - maxOf(lb, t), color)
        rect(context, x2 - t, y1 + maxOf(rt, t), x2, y2 - maxOf(rb, t), color)

        if (lt > 0) gpuArc(context, x1, y1, x1 + r, y1 + r, -1f, -1f, 0f, 0f, color, color, inner)
        if (rt > 0) gpuArc(context, x2 - r, y1, x2, y1 + r, 0f, -1f, 1f, 0f, color, color, inner)
        if (lb > 0) gpuArc(context, x1, y2 - r, x1 + r, y2, -1f, 0f, 0f, 1f, color, color, inner)
        if (rb > 0) gpuArc(context, x2 - r, y2 - r, x2, y2, 0f, 0f, 1f, 1f, color, color, inner)
    }

    /** Horizontal inset of a circular corner of radius [r], indexed by the pixel row's distance from the flat edge. */
    private fun insets(r: Int): FloatArray = insetTables[r] ?: FloatArray(r) { dy ->
        val d = r - (dy + 0.5f)
        val inner = (r * r).toFloat() - d * d
        if (inner <= 0f) r.toFloat() else r - sqrt(inner)
    }.also { insetTables[r] = it }

    fun alphaOf(color: Int): Int = (color ushr 24) and 0xFF

    /** [color] with its alpha multiplied by [factor]; the RGB is left alone. */
    fun scaleAlpha(
        color: Int,
        factor: Float,
    ): Int {
        val a = (alphaOf(color) * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (a shl 24) or (color and 0xFFFFFF)
    }

    fun withAlpha(
        color: Int,
        alpha: Int,
    ): Int = (alpha.coerceIn(0, 255) shl 24) or (color and 0xFFFFFF)

    /** Component-wise ARGB interpolation, alpha included. */
    fun lerpArgb(
        a: Int,
        b: Int,
        t: Float,
    ): Int {
        val f = t.coerceIn(0f, 1f)
        val aa = (a ushr 24) and 0xFF
        val ar = (a shr 16) and 0xFF
        val ag = (a shr 8) and 0xFF
        val ab = a and 0xFF
        val ba = (b ushr 24) and 0xFF
        val br = (b shr 16) and 0xFF
        val bg = (b shr 8) and 0xFF
        val bb = b and 0xFF
        return (((aa + (ba - aa) * f).toInt() and 0xFF) shl 24) or
            (((ar + (br - ar) * f).toInt() and 0xFF) shl 16) or
            (((ag + (bg - ag) * f).toInt() and 0xFF) shl 8) or
            ((ab + (bb - ab) * f).toInt() and 0xFF)
    }

    /** Multiplies every channel of [color] by [factor], clamping, and keeps the alpha. */
    fun shade(
        color: Int,
        factor: Float,
    ): Int {
        val r = (((color shr 16) and 0xFF) * factor).toInt().coerceIn(0, 255)
        val g = (((color shr 8) and 0xFF) * factor).toInt().coerceIn(0, 255)
        val b = ((color and 0xFF) * factor).toInt().coerceIn(0, 255)
        return (color and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
    }

    /**
     * One pixel row from [xa] to [xb] in continuous coordinates, with the partially covered pixel
     * at each end drawn at proportional alpha.
     */
    private fun span(
        context: GuiGraphicsExtractor,
        xa: Float,
        xb: Float,
        y: Int,
        color: Int,
    ) {
        if (xb - xa <= MIN_COVERAGE) return
        val ia = floor(xa).toInt()
        val ib = floor(xb).toInt()

        if (ia == ib) {
            rect(context, ia, y, ia + 1, y + 1, scaleAlpha(color, xb - xa))
            return
        }

        val leftCoverage = (ia + 1) - xa
        if (leftCoverage > MIN_COVERAGE) {
            rect(context, ia, y, ia + 1, y + 1, if (leftCoverage >= 1f) color else scaleAlpha(color, leftCoverage))
        }
        if (ib > ia + 1) rect(context, ia + 1, y, ib, y + 1, color)
        val rightCoverage = xb - ib
        if (rightCoverage > MIN_COVERAGE) rect(context, ib, y, ib + 1, y + 1, scaleAlpha(color, rightCoverage))
    }

    /** Radius clamped so opposing corners can never overlap. */
    private fun clampRadius(
        radius: Int,
        w: Int,
        h: Int,
    ): Int = radius.coerceIn(0, minOf(MAX_RADIUS, minOf(w, h) / 2))

    fun roundedRect(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        radius: Int,
        color: Int,
        corners: Int = CORNERS_ALL,
    ) {
        if (x2 <= x1 || y2 <= y1 || alphaOf(color) == 0) return

        val r = clampRadius(radius, x2 - x1, y2 - y1)
        if (r <= 0 || corners == CORNERS_NONE) {
            rect(context, x1, y1, x2, y2, color)
            return
        }
        if (smooth()) {
            gpuRounded(context, x1, y1, x2, y2, r, color, color, corners)
            return
        }

        batch {
            val table = insets(r)
            for (dy in 0 until r) {
                val left = if (corners and CORNER_TL != 0) table[dy] else 0f
                val right = if (corners and CORNER_TR != 0) table[dy] else 0f
                span(context, x1 + left, x2 - right, y1 + dy, color)
            }
            if (y2 - r > y1 + r) rect(context, x1, y1 + r, x2, y2 - r, color)
            for (dy in 0 until r) {
                val left = if (corners and CORNER_BL != 0) table[dy] else 0f
                val right = if (corners and CORNER_BR != 0) table[dy] else 0f
                span(context, x1 + left, x2 - right, y2 - 1 - dy, color)
            }
        }
    }

    /** Vertical gradient with the same rounded silhouette as [roundedRect]. */
    fun roundedGradient(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        radius: Int,
        top: Int,
        bottom: Int,
        corners: Int = CORNERS_ALL,
    ) {
        if (x2 <= x1 || y2 <= y1) return
        if (alphaOf(top) == 0 && alphaOf(bottom) == 0) return

        val h = (y2 - y1).toFloat()
        val r = clampRadius(radius, x2 - x1, y2 - y1)
        if (r <= 0 || corners == CORNERS_NONE) {
            gradientV(context, x1, y1, x2, y2, top, bottom)
            return
        }
        if (smooth()) {
            gpuRounded(context, x1, y1, x2, y2, r, top, bottom, corners)
            return
        }

        batch {
            val table = insets(r)
            for (dy in 0 until r) {
                val left = if (corners and CORNER_TL != 0) table[dy] else 0f
                val right = if (corners and CORNER_TR != 0) table[dy] else 0f
                span(context, x1 + left, x2 - right, y1 + dy, lerpArgb(top, bottom, (dy + 0.5f) / h))
            }
            if (y2 - r > y1 + r) {
                gradientV(
                    context,
                    x1,
                    y1 + r,
                    x2,
                    y2 - r,
                    lerpArgb(top, bottom, r / h),
                    lerpArgb(top, bottom, (h - r) / h),
                )
            }
            for (dy in 0 until r) {
                val left = if (corners and CORNER_BL != 0) table[dy] else 0f
                val right = if (corners and CORNER_BR != 0) table[dy] else 0f
                val y = y2 - 1 - dy
                span(context, x1 + left, x2 - right, y, lerpArgb(top, bottom, (y - y1 + 0.5f) / h))
            }
        }
    }

    /** Hollow rounded rect. */
    fun roundedOutline(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        radius: Int,
        color: Int,
        thickness: Int = 1,
        corners: Int = CORNERS_ALL,
    ) {
        if (x2 <= x1 || y2 <= y1 || alphaOf(color) == 0) return

        val w = x2 - x1
        val h = y2 - y1
        val r = clampRadius(radius, w, h)
        val maxThickness = maxOf(1, if (r > 0) r else minOf(w, h) / 2)
        val t = thickness.coerceIn(1, maxThickness)

        if (r <= 0 || corners == CORNERS_NONE) {
            rect(context, x1, y1, x2, y1 + t, color)
            rect(context, x1, y2 - t, x2, y2, color)
            rect(context, x1, y1 + t, x1 + t, y2 - t, color)
            rect(context, x2 - t, y1 + t, x2, y2 - t, color)
            return
        }
        if (smooth()) {
            gpuOutline(context, x1, y1, x2, y2, r, t, color, corners)
            return
        }

        batch {
            val outer = insets(r)
            val innerRadius = r - t
            val inner = if (innerRadius > 0) insets(innerRadius) else null

            if (y2 - r > y1 + r) {
                rect(context, x1, y1 + r, x1 + t, y2 - r, color)
                rect(context, x2 - t, y1 + r, x2, y2 - r, color)
            }

            for (band in 0..1) {
                val top = band == 0
                val leftRounded = corners and (if (top) CORNER_TL else CORNER_BL) != 0
                val rightRounded = corners and (if (top) CORNER_TR else CORNER_BR) != 0
                for (dy in 0 until r) {
                    val y = if (top) y1 + dy else y2 - 1 - dy
                    val leftOuter = if (leftRounded) outer[dy] else 0f
                    val rightOuter = if (rightRounded) outer[dy] else 0f

                    if (dy < t) {
                        // Still inside the flat part of the border, so the ring is solid across.
                        span(context, x1 + leftOuter, x2 - rightOuter, y, color)
                        continue
                    }

                    span(context, x1 + leftOuter, x1 + innerInset(dy, t, innerRadius, inner, leftRounded), y, color)
                    span(context, x2 - innerInset(dy, t, innerRadius, inner, rightRounded), x2 - rightOuter, y, color)
                }
            }
        }
    }

    private fun innerInset(
        dy: Int,
        thickness: Int,
        innerRadius: Int,
        inner: FloatArray?,
        rounded: Boolean,
    ): Float {
        if (!rounded || inner == null) return thickness.toFloat()
        val dyi = dy - thickness
        return if (dyi in 0 until innerRadius) thickness + inner[dyi] else thickness.toFloat()
    }

    /**
     * Soft drop shadow: concentric rounded rects fading outward, drawn largest first so their
     * alphas compound into a falloff.
     */
    fun roundedShadow(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        radius: Int,
        color: Int,
        spread: Int = 2,
    ) {
        if (spread <= 0 || alphaOf(color) == 0) return
        batch {
            for (i in spread downTo 1) {
                // Quadratic falloff reads closer to a real gaussian than a linear ramp.
                val f = 1f - i.toFloat() / (spread + 1)
                roundedRect(context, x1 - i, y1 - i, x2 + i, y2 + i, radius + i, scaleAlpha(color, f * f))
            }
        }
    }

    /** Rounded progress/scroll track filled from the left. */
    fun roundedProgress(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        radius: Int,
        fraction: Float,
        track: Int,
        fill: Int,
    ) {
        batch {
            roundedRect(context, x1, y1, x2, y2, radius, track)
            val filled = ((x2 - x1) * fraction.coerceIn(0f, 1f)).toInt()
            if (filled > 0) {
                val corners = if (filled >= x2 - x1) CORNERS_ALL else CORNERS_LEFT
                roundedRect(context, x1, y1, x1 + filled, y2, radius, fill, corners)
            }
        }
    }

    /** Filled circle, used for slider and toggle knobs. */
    fun circle(
        context: GuiGraphicsExtractor,
        centerX: Int,
        centerY: Int,
        diameter: Int,
        color: Int,
    ) {
        val d = diameter.coerceAtLeast(1)
        val x1 = centerX - d / 2
        val y1 = centerY - d / 2
        roundedRect(context, x1, y1, x1 + d, y1 + d, d / 2, color)
    }

    // ---- fractional geometry: pixel-exact outlines and smooth shadows, falling back to the shapes above without the
    // GPU path ----

    /** GUI units per screen pixel under the current transform: the width of a hairline. */
    fun pixel(context: GuiGraphicsExtractor): Float {
        val pose = context.pose()
        val scale = sqrt(pose.m00() * pose.m00() + pose.m01() * pose.m01()).coerceAtLeast(1.0e-4f)
        val gui = DelicateMod.mc.window.guiScale.coerceAtLeast(1)
        return 1f / (gui * scale)
    }

    /** [v] moved onto the nearest screen pixel boundary, so a hard edge lands where its neighbours expect it. */
    fun snap(
        context: GuiGraphicsExtractor,
        v: Float,
    ): Float {
        val px = pixel(context)
        return Math.round(v / px) * px
    }

    fun fill(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        color: Int,
    ) {
        if (x2 <= x1 || y2 <= y1 || alphaOf(color) == 0) return
        if (!flat()) {
            rect(context, Math.round(x1), Math.round(y1), Math.round(x2), Math.round(y2), color)
            return
        }
        RoundedCorners.quad(context, x1, y1, x2, y2, 0f, 0f, 0f, 0f, color, color, color, color, 0f, 0f, 0f, scissor(context))
    }

    fun fillGradient(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        topLeft: Int,
        topRight: Int,
        bottomRight: Int,
        bottomLeft: Int,
    ) {
        if (x2 <= x1 || y2 <= y1) return
        if (!flat()) {
            gradientV(context, Math.round(x1), Math.round(y1), Math.round(x2), Math.round(y2), topLeft, bottomLeft)
            return
        }
        RoundedCorners.quad(context, x1, y1, x2, y2, 0f, 0f, 0f, 0f, topLeft, topRight, bottomRight, bottomLeft, 0f, 0f, 0f, scissor(context))
    }

    /** A rounded rectangle at fractional coordinates, optionally shaded from [top] to [bottom]. */
    fun fillRounded(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float,
        top: Int,
        bottom: Int = top,
        corners: Int = CORNERS_ALL,
    ) {
        if (x2 <= x1 || y2 <= y1) return
        if (alphaOf(top) == 0 && alphaOf(bottom) == 0) return
        val r = radius.coerceIn(0f, min(x2 - x1, y2 - y1) / 2f)
        if (!smooth()) {
            roundedGradient(context, Math.round(x1), Math.round(y1), Math.round(x2), Math.round(y2), Math.round(r), top, bottom, corners)
            return
        }
        if (r <= 0f || corners == CORNERS_NONE) {
            fillGradient(context, x1, y1, x2, y2, top, top, bottom, bottom)
            return
        }
        val h = y2 - y1

        fun at(y: Float) = if (top == bottom) top else lerpArgb(top, bottom, (y - y1) / h)

        val lt = if (corners and CORNER_TL != 0) r else 0f
        val rt = if (corners and CORNER_TR != 0) r else 0f
        val lb = if (corners and CORNER_BL != 0) r else 0f
        val rb = if (corners and CORNER_BR != 0) r else 0f
        val clip = scissor(context)
        batch {
            fillGradient(context, x1 + lt, y1, x2 - rt, y1 + r, at(y1), at(y1), at(y1 + r), at(y1 + r))
            fillGradient(context, x1, y1 + r, x2, y2 - r, at(y1 + r), at(y1 + r), at(y2 - r), at(y2 - r))
            fillGradient(context, x1 + lb, y2 - r, x2 - rb, y2, at(y2 - r), at(y2 - r), at(y2), at(y2))
            if (lt > 0f) arc(context, x1, y1, x1 + r, y1 + r, -1f, -1f, 0f, 0f, at(y1), at(y1 + r), 0f, 0f, clip)
            if (rt > 0f) arc(context, x2 - r, y1, x2, y1 + r, 0f, -1f, 1f, 0f, at(y1), at(y1 + r), 0f, 0f, clip)
            if (lb > 0f) arc(context, x1, y2 - r, x1 + r, y2, -1f, 0f, 0f, 1f, at(y2 - r), at(y2), 0f, 0f, clip)
            if (rb > 0f) arc(context, x2 - r, y2 - r, x2, y2, 0f, 0f, 1f, 1f, at(y2 - r), at(y2), 0f, 0f, clip)
        }
    }

    /** A rounded rectangle shaded from [left] to [right]. */
    fun fillRoundedH(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float,
        left: Int,
        right: Int,
        corners: Int = CORNERS_ALL,
    ) {
        if (x2 <= x1 || y2 <= y1) return
        if (alphaOf(left) == 0 && alphaOf(right) == 0) return
        val r = radius.coerceIn(0f, min(x2 - x1, y2 - y1) / 2f)
        if (!smooth() || r <= 0f || corners == CORNERS_NONE) {
            fillGradient(context, x1, y1, x2, y2, left, right, right, left)
            return
        }
        val w = x2 - x1

        fun at(x: Float) = if (left == right) left else lerpArgb(left, right, (x - x1) / w)

        val lt = if (corners and CORNER_TL != 0) r else 0f
        val rt = if (corners and CORNER_TR != 0) r else 0f
        val lb = if (corners and CORNER_BL != 0) r else 0f
        val rb = if (corners and CORNER_BR != 0) r else 0f
        val clip = scissor(context)
        batch {
            fillGradient(context, x1 + lt, y1, x2 - rt, y1 + r, at(x1 + lt), at(x2 - rt), at(x2 - rt), at(x1 + lt))
            fillGradient(context, x1, y1 + r, x2, y2 - r, at(x1), at(x2), at(x2), at(x1))
            fillGradient(context, x1 + lb, y2 - r, x2 - rb, y2, at(x1 + lb), at(x2 - rb), at(x2 - rb), at(x1 + lb))
            val l = at(x1)
            val lr = at(x1 + r)
            val rl = at(x2 - r)
            val rr = at(x2)
            if (lt > 0f) RoundedCorners.quad(context, x1, y1, x1 + r, y1 + r, -1f, -1f, 0f, 0f, l, lr, lr, l, 0f, 0f, 0f, clip)
            if (rt > 0f) RoundedCorners.quad(context, x2 - r, y1, x2, y1 + r, 0f, -1f, 1f, 0f, rl, rr, rr, rl, 0f, 0f, 0f, clip)
            if (lb > 0f) RoundedCorners.quad(context, x1, y2 - r, x1 + r, y2, -1f, 0f, 0f, 1f, l, lr, lr, l, 0f, 0f, 0f, clip)
            if (rb > 0f) RoundedCorners.quad(context, x2 - r, y2 - r, x2, y2, 0f, 0f, 1f, 1f, rl, rr, rr, rl, 0f, 0f, 0f, clip)
        }
    }

    /**
     * The outline of a rounded rectangle, [widthPx] screen pixels wide at every GUI scale, drawn just inside the edge.
     */
    fun strokeRounded(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float,
        color: Int,
        widthPx: Float = 1f,
        corners: Int = CORNERS_ALL,
    ) {
        if (x2 <= x1 || y2 <= y1 || alphaOf(color) == 0) return
        val r = radius.coerceIn(0f, min(x2 - x1, y2 - y1) / 2f)
        if (!smooth()) {
            roundedOutline(context, Math.round(x1), Math.round(y1), Math.round(x2), Math.round(y2), Math.round(r), color, 1, corners)
            return
        }
        val t = widthPx * pixel(context)
        val lt = if (corners and CORNER_TL != 0) r else 0f
        val rt = if (corners and CORNER_TR != 0) r else 0f
        val lb = if (corners and CORNER_BL != 0) r else 0f
        val rb = if (corners and CORNER_BR != 0) r else 0f
        val clip = scissor(context)
        batch {
            fill(context, x1 + lt, y1, x2 - rt, y1 + t, color)
            fill(context, x1 + lb, y2 - t, x2 - rb, y2, color)
            fill(context, x1, y1 + max(lt, t), x1 + t, y2 - max(lb, t), color)
            fill(context, x2 - t, y1 + max(rt, t), x2, y2 - max(rb, t), color)
            if (lt > 0f) arc(context, x1, y1, x1 + r, y1 + r, -1f, -1f, 0f, 0f, color, color, 0f, widthPx, clip)
            if (rt > 0f) arc(context, x2 - r, y1, x2, y1 + r, 0f, -1f, 1f, 0f, color, color, 0f, widthPx, clip)
            if (lb > 0f) arc(context, x1, y2 - r, x1 + r, y2, -1f, 0f, 0f, 1f, color, color, 0f, widthPx, clip)
            if (rb > 0f) arc(context, x2 - r, y2 - r, x2, y2, 0f, 0f, 1f, 1f, color, color, 0f, widthPx, clip)
        }
    }

    /**
     * A soft shadow or glow around a rounded rectangle, fading to nothing [blur] units outside it. One element, nine
     * quads.
     */
    fun softShadow(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float,
        blur: Float,
        color: Int,
    ) {
        if (x2 <= x1 || y2 <= y1 || blur <= 0f || alphaOf(color) == 0) return
        if (!smooth()) {
            roundedShadow(context, Math.round(x1), Math.round(y1), Math.round(x2), Math.round(y2), Math.round(radius), color, ceil(blur / 2f).toInt())
            return
        }
        val ox1 = x1 - blur
        val oy1 = y1 - blur
        val ox2 = x2 + blur
        val oy2 = y2 + blur
        val r = (radius.coerceAtLeast(0f) + blur).coerceAtMost(min(ox2 - ox1, oy2 - oy1) / 2f)
        // The share of the corner over which the edge fades; 1/127 is the finest the vertex can carry.
        val soft = (blur / r).coerceIn(1f / 127f, 1f)
        val clip = scissor(context)
        val c = color
        batch {
            // Centre, then the four bands with their distance running across them, then the corners.
            fill(context, ox1 + r, oy1 + r, ox2 - r, oy2 - r, c)
            arc(context, ox1 + r, oy1, ox2 - r, oy1 + r, 0f, -1f, 0f, 0f, c, c, soft, 0f, clip)
            arc(context, ox1 + r, oy2 - r, ox2 - r, oy2, 0f, 0f, 0f, 1f, c, c, soft, 0f, clip)
            arc(context, ox1, oy1 + r, ox1 + r, oy2 - r, -1f, 0f, 0f, 0f, c, c, soft, 0f, clip)
            arc(context, ox2 - r, oy1 + r, ox2, oy2 - r, 0f, 0f, 1f, 0f, c, c, soft, 0f, clip)
            arc(context, ox1, oy1, ox1 + r, oy1 + r, -1f, -1f, 0f, 0f, c, c, soft, 0f, clip)
            arc(context, ox2 - r, oy1, ox2, oy1 + r, 0f, -1f, 1f, 0f, c, c, soft, 0f, clip)
            arc(context, ox1, oy2 - r, ox1 + r, oy2, -1f, 0f, 0f, 1f, c, c, soft, 0f, clip)
            arc(context, ox2 - r, oy2 - r, ox2, oy2, 0f, 0f, 1f, 1f, c, c, soft, 0f, clip)
        }
    }

    /**
     * A living entity's model in the box [x1]..[x2], [y1]..[y2], turned to look at ([lookX], [lookY]). Vanilla draws it
     * apart from the GUI and ignores the pose, so the box, [size] and point are transformed here.
     */
    fun model(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        size: Int,
        lookX: Float,
        lookY: Float,
        entity: LivingEntity,
    ) {
        val m = context.pose()
        val scale = sqrt(m.m00() * m.m00() + m.m01() * m.m01())

        fun px(
            x: Float,
            y: Float,
        ) = m.m00() * x + m.m10() * y + m.m20()

        fun py(
            x: Float,
            y: Float,
        ) = m.m01() * x + m.m11() * y + m.m21()
        InventoryScreen.extractEntityInInventoryFollowsMouse(
            context,
            Math.round(px(x1.toFloat(), y1.toFloat())),
            Math.round(py(x1.toFloat(), y1.toFloat())),
            Math.round(px(x2.toFloat(), y2.toFloat())),
            Math.round(py(x2.toFloat(), y2.toFloat())),
            Math.round(size * scale).coerceAtLeast(1),
            0.0625f,
            px(lookX, lookY),
            py(lookX, lookY),
            entity,
        )
    }

    /** A filled circle at a fractional centre. */
    fun disc(
        context: GuiGraphicsExtractor,
        cx: Float,
        cy: Float,
        diameter: Float,
        color: Int,
    ) {
        val r = diameter / 2f
        fillRounded(context, cx - r, cy - r, cx + r, cy + r, r, color)
    }

    /** A ring at a fractional centre, [widthPx] screen pixels wide. */
    fun ring(
        context: GuiGraphicsExtractor,
        cx: Float,
        cy: Float,
        diameter: Float,
        color: Int,
        widthPx: Float = 1f,
    ) {
        val r = diameter / 2f
        strokeRounded(context, cx - r, cy - r, cx + r, cy + r, r, color, widthPx)
    }

    private fun arc(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        u1: Float,
        v1: Float,
        u2: Float,
        v2: Float,
        top: Int,
        bottom: Int,
        softness: Float,
        strokePx: Float,
        clip: ScreenRectangle?,
    ) {
        if (x2 <= x1 || y2 <= y1) return
        RoundedCorners.quad(context, x1, y1, x2, y2, u1, v1, u2, v2, top, top, bottom, bottom, 0f, softness, strokePx, clip)
    }
}
