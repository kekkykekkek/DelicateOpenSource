package dev.delicate.render

import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.RenderStyle
import dev.delicate.module.setting.ModColor
import net.minecraft.world.phys.AABB
import kotlin.math.roundToInt

/** How every box in the world is drawn. */
object BoxStyle {
    /** Corner brackets read better at a distance than a full wireframe. */
    enum class Shape(
        val display: String,
    ) {
        CORNERS("Corners"),
        OUTLINE("Outline"),
        BOTH("Both"),
        FILL("Fill"),
        ;

        val drawsCorners get() = this == CORNERS || this == BOTH
        val drawsOutline get() = this == OUTLINE || this == BOTH
    }

    val SHAPES = Shape.entries.map { it.display }

    /** Shape names as a module's own setting, with the shared one first. */
    val SHAPE_OPTIONS = listOf(INHERIT) + SHAPES

    private val scratch = ModColor()

    private val style: RenderStyle? get() = ModuleManager.get<RenderStyle>()

    fun shape(): Shape = style?.shape() ?: Shape.CORNERS

    /** The shape a module asks for, where index 0 means "whatever the client is using". */
    fun shapeFor(index: Int): Shape = if (index <= 0) shape() else Shape.entries[(index - 1).coerceIn(0, Shape.entries.size - 1)]

    fun lineWidth(): Float = style?.lineWidth?.value ?: 2f

    fun cornerSize(): Float = style?.cornerSize?.value ?: 0.3f

    fun fillStrength(): Float = (style?.fillStrength?.value ?: 25) / 100f

    fun outlineStrength(): Float = (style?.outlineStrength?.value ?: 90) / 100f

    fun gradient(): Boolean = style?.gradient?.value ?: true

    fun glow(): Boolean = style?.glow?.value ?: true

    fun glowStrength(): Float = (style?.glowStrength?.value ?: 30) / 100f

    /** 0.85..1 slow sine so everything drawn breathes together. */
    fun pulse(): Float {
        if (style?.pulse?.value == false) return 1f
        val t = (System.nanoTime() / 1.0e9) * 2.2
        return (0.925 + 0.075 * kotlin.math.sin(t)).toFloat()
    }

    fun inset(): Double = (style?.inset?.value ?: 0.02f).toDouble()

    /** Full strength up close, fading to nothing at [maxDistanceSq]. */
    fun fade(
        distanceSq: Double,
        maxDistanceSq: Double,
    ): Float {
        val module = style
        if (module?.distanceFade?.value == false) return 1f
        if (maxDistanceSq <= 0.0) return 1f

        val start = (module?.fadeStart?.value ?: 0.55f).toDouble()
        val fraction = (distanceSq / maxDistanceSq).coerceIn(0.0, 1.0)
        if (fraction <= start) return 1f
        return ((1.0 - fraction) / (1.0 - start)).toFloat().coerceIn(0f, 1f)
    }

    /** Changes whenever a setting that shapes a drawn box changes, so meshes kept on the GPU know to rebuild. */
    fun signature(shape: Shape): Int {
        var hash = shape.ordinal
        hash = hash * 31 + lineWidth().toBits()
        hash = hash * 31 + cornerSize().toBits()
        hash = hash * 31 + fillStrength().toBits()
        hash = hash * 31 + outlineStrength().toBits()
        hash = hash * 31 + glowStrength().toBits()
        hash = hash * 31 + inset().hashCode()
        hash = hash * 31 + (if (gradient()) 1 else 0) + (if (glow()) 2 else 0)
        return hash
    }

    fun growEnabled(): Boolean = style?.growIn?.value ?: true

    fun growFrames(): Int = style?.growFrames?.value ?: 8

    /** Draws [box] in [rgb] at [strength] (0..1, fade included); [breathe] off leaves the pulse to the caller, as GPU meshes do. */
    fun draw(
        scope: GeometrySink,
        box: AABB,
        rgb: Int,
        strength: Float,
        shape: Shape = shape(),
        width: Float = lineWidth(),
        breathe: Boolean = true,
    ) {
        if (strength <= 0.004f) return

        val glowing = glow() && shape != Shape.FILL
        val strength = (if (breathe) strength * pulse() else strength).coerceIn(0f, 1f)
        val drawn = box.inset(inset())

        if (shape == Shape.FILL || fillStrength() > 0f) {
            val alpha = 255f * strength * if (shape == Shape.FILL) 1f else fillStrength()
            if (alpha >= 1f) {
                if (gradient()) {
                    scope.gradientBox(drawn, rgb, alpha.roundToInt(), (alpha * 0.25f).roundToInt())
                } else {
                    tint(rgb, alpha.roundToInt())
                    scope.filledBox(drawn, scratch)
                }
            }
        }

        if (shape == Shape.FILL) return

        val edgeAlpha = 255f * strength * outlineStrength()
        if (edgeAlpha < 1f) return
        tint(rgb, edgeAlpha.roundToInt())

        if (glowing) {
            // Wide, faint pass under the crisp one; reads as a halo.
            val halo = 255f * strength * glowStrength()
            if (halo >= 1f) {
                tint(rgb, halo.roundToInt())
                if (shape.drawsOutline) scope.outlineBox(drawn, scratch, width * 2.6f)
                if (shape.drawsCorners) corners(scope, drawn, width * 2.6f)
            }
            tint(rgb, edgeAlpha.roundToInt())
        }
        if (shape.drawsOutline) scope.outlineBox(drawn, scratch, width)
        if (shape.drawsCorners) corners(scope, drawn, width)
    }

    /** Brackets at the eight corners; the shape stays readable however small the box is. */
    fun corners(
        scope: GeometrySink,
        box: AABB,
        width: Float,
        color: ModColor = scratch,
    ) = cornerStrokes(box) { ax, ay, az, bx, by, bz, nx, ny, nz ->
        scope.lineWithNormal(ax, ay, az, bx, by, bz, nx, ny, nz, color, width)
    }

    /** Hands [stroke] each of the 24 bracket lines at [box]'s corners, with the line's axis as its normal. */
    inline fun cornerStrokes(
        box: AABB,
        stroke: (ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double, nx: Float, ny: Float, nz: Float) -> Unit,
    ) {
        val fraction = cornerSize()
        val lx = ((box.maxX - box.minX) * fraction).coerceAtMost((box.maxX - box.minX) / 2)
        val ly = ((box.maxY - box.minY) * fraction).coerceAtMost((box.maxY - box.minY) / 2)
        val lz = ((box.maxZ - box.minZ) * fraction).coerceAtMost((box.maxZ - box.minZ) / 2)

        for (xi in 0..1) {
            for (yi in 0..1) {
                for (zi in 0..1) {
                    val x = if (xi == 0) box.minX else box.maxX
                    val y = if (yi == 0) box.minY else box.maxY
                    val z = if (zi == 0) box.minZ else box.maxZ
                    val sx = if (xi == 0) lx else -lx
                    val sy = if (yi == 0) ly else -ly
                    val sz = if (zi == 0) lz else -lz

                    stroke(x, y, z, x + sx, y, z, 1f, 0f, 0f)
                    stroke(x, y, z, x, y + sy, z, 0f, 1f, 0f)
                    stroke(x, y, z, x, y, z + sz, 0f, 0f, 1f)
                }
            }
        }
    }

    private fun tint(
        rgb: Int,
        alpha: Int,
    ) {
        scratch.r = rgb shr 16 and 0xFF
        scratch.g = rgb shr 8 and 0xFF
        scratch.b = rgb and 0xFF
        scratch.a = alpha.coerceIn(0, 255)
    }

    /** Pulls a box in from the block faces so neighbours never z-fight along a shared edge. */
    private fun AABB.inset(amount: Double): AABB {
        if (amount <= 0.0) return this
        val room = minOf(maxX - minX, maxY - minY, maxZ - minZ) / 2.0 - 0.001
        val taken = amount.coerceAtMost(room.coerceAtLeast(0.0))
        if (taken <= 0.0) return this
        return AABB(minX + taken, minY + taken, minZ + taken, maxX - taken, maxY - taken, maxZ - taken)
    }

    const val INHERIT = "Inherit"
}

/** Remembers when each drawn thing was first seen, so it can grow into place instead of appearing at full size. */
class Appear {
    private val born = HashMap<Long, Long>()

    private var frame = 0L

    /** Call once per frame before drawing. */
    fun beginFrame() {
        frame++
    }

    /** 0.45 to 1 over the configured frames, eased so it settles rather than snaps. */
    fun factor(key: Long): Float {
        if (!BoxStyle.growEnabled()) {
            born[key] = frame
            return 1f
        }

        val start = born.getOrPut(key) { frame }
        val frames = BoxStyle.growFrames()
        val age = frame - start
        if (age >= frames) return 1f

        val t = age.toFloat() / frames
        return 0.45f + 0.55f * (1f - (1f - t) * (1f - t))
    }

    /** Whether [key] has been seen and finished growing, without counting this as seeing it. */
    fun settled(key: Long): Boolean {
        if (!BoxStyle.growEnabled()) return true
        val start = born[key] ?: return false
        return frame - start >= BoxStyle.growFrames()
    }

    /** Forgets anything not seen for a while, so the map cannot grow without bound. */
    fun retain(keys: Set<Long>) {
        if (born.size > keys.size * 2 + 64) born.keys.retainAll(keys)
    }

    fun clear() {
        born.clear()
    }
}

/**
 * Grows entity boxes in as they appear and fades them out as they leave. Keyed by entity id; remembers each box so one
 * that vanishes can still be drawn for a few frames. Honours RenderStyle's grow toggle and frame count.
 */
class EspAppear {
    private class Seen(
        var box: AABB,
        var rgb: Int,
        var strength: Float,
        val born: Long,
        var last: Long,
    )

    private val seen = HashMap<Long, Seen>()
    private var frame = 0L

    /** Call once per frame before drawing the present entities. */
    fun beginFrame() {
        frame++
    }

    /** Records a present entity and returns its grow-in factor (START..1; 1 when settled or the animation is off). */
    fun present(
        key: Long,
        box: AABB,
        rgb: Int,
        strength: Float,
    ): Float {
        val existing = seen[key]
        if (existing == null) {
            seen[key] = Seen(box, rgb, strength, frame, frame)
            return if (BoxStyle.growEnabled()) START else 1f
        }
        existing.box = box
        existing.rgb = rgb
        existing.strength = strength
        existing.last = frame
        if (!BoxStyle.growEnabled()) return 1f
        val frames = BoxStyle.growFrames().coerceAtLeast(1)
        val age = frame - existing.born
        if (age >= frames) return 1f
        val t = age.toFloat() / frames
        return START + (1f - START) * (1f - (1f - t) * (1f - t))
    }

    /** Draws the boxes of entities seen before but gone this frame, shrinking and fading out, then forgets them. */
    fun drawLeaving(draw: (box: AABB, rgb: Int, strength: Float) -> Unit) {
        val animate = BoxStyle.growEnabled()
        val frames = BoxStyle.growFrames().coerceAtLeast(1)
        val iterator = seen.entries.iterator()
        while (iterator.hasNext()) {
            val s = iterator.next().value
            if (s.last == frame) continue
            if (!animate) {
                iterator.remove()
                continue
            }
            val gone = frame - s.last
            if (gone > frames) {
                iterator.remove()
                continue
            }
            val t = gone.toFloat() / frames
            val leave = 1f - t * t
            if (leave <= 0.01f) {
                iterator.remove()
                continue
            }
            draw(s.box.scaleAround(leave), s.rgb, s.strength * leave)
        }
    }

    fun clear() {
        seen.clear()
    }

    private companion object {
        const val START = 0.45f
    }
}

/** Scales a box toward its centre, for the appear animation. */
fun AABB.scaleAround(factor: Float): AABB {
    if (factor >= 0.999f) return this
    val centre = center
    val hx = (maxX - minX) / 2 * factor
    val hy = (maxY - minY) / 2 * factor
    val hz = (maxZ - minZ) / 2 * factor
    return AABB(centre.x - hx, centre.y - hy, centre.z - hz, centre.x + hx, centre.y + hy, centre.z + hz)
}
