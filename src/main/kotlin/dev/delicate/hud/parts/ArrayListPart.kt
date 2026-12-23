package dev.delicate.hud.parts

import dev.delicate.config.GlobalSettings
import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.SharpFonts
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.mixin.accessor.ToastManagerAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.NoRender
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import java.awt.Color
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** The list of enabled modules, longest against the anchored edge. */
class ArrayListPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "arraylist",
        displayName = "Array List",
        anchorH = HudEditor.HAnchor.RIGHT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 2,
        offsetY = 2,
    ) {
    // "Color" keeps the key it had before the redesign, so saved colours still load.
    private val colour = color("Color", default = ModColor(119, 68, 255, 255), prefix = false)
    private val mode =
        enum(
            "Mode",
            listOf(MODE_CRYSTAL, MODE_STATIC, MODE_WAVE, MODE_RAINBOW),
            0,
            "Crystal shades the colour lighter down the list with a slow glint; Wave blends into the Second Color; " +
                "Rainbow cycles the hue",
        )
    private val colourB =
        color("Second Color", default = ModColor(255, 85, 255, 255)).alias("Array List Color2").also { c -> c.visibleWhen { toggle.value && mode.current == MODE_WAVE } }
    private val waveSpeed = float("Wave Speed", "How fast the colours move", default = 1.5f, min = 0.1f, max = 5f).alias("Array List WaveSpeed")
    private val waveSpread =
        float("Wave Spread", "How far apart neighbouring lines are in the colour cycle", default = 0.35f, min = 0f, max = 2f).alias("Array List WaveSpread")

    private val info = bool("Info", "Show each module's mode or state after its name, in grey", true)
    private val background = bool("Background", "A dark strip behind each line", true)
    private val backgroundAlpha = int("Background Alpha", "How dark the strip is", 120, 0, 255)
    private val line = enum("Line", listOf(LINE_SIDE, LINE_OUTLINE, LINE_NONE), 0, "A bar on the anchored edge, or a line around the whole list")
    private val sort = enum("Sort", listOf(SORT_WIDTH, SORT_ALPHA), 0, "Longest first, or alphabetical")
    private val lowercase = bool("Lowercase", "Write module names in lower case", false)
    private val hideRender = bool("Hide Render", "Leave render modules out: they are rarely what you need to see", false)
    private val animation =
        enum(
            "Animation",
            listOf(ANIM_SLIDE, ANIM_DASH, ANIM_FADE, ANIM_NONE),
            0,
            "How lines arrive and leave. Dash slides with a short trail behind it",
        )
    private val slide = bool("Slide", "Animate lines in and out", true)

    /** One line of the list, with where it is drawn now and where it is going. */
    private class Entry(
        val module: Module,
    ) {
        var text = ""
        var suffix = ""
        var textW = 0
        var totalW = 0

        /** The font build the widths were measured with; see [SharpFonts.generation]. */
        var measuredFor = -1

        /** 0 while off-screen, 1 fully in. */
        var shown = 0f
        var leaving = false
        var y = Float.NaN
        var targetRow = 0
    }

    private val entries = LinkedHashMap<Module, Entry>()
    private val order = ArrayList<Entry>(32)
    private var lastFrameNs = 0L
    private var started = false

    override fun measure(tr: Font) {
        val lineH = rowHeight(tr)
        rebuild(tr)
        if (order.isEmpty()) {
            element.w = MIN_W
            element.h = lineH
            return
        }
        var widest = 0
        for (e in order) if (e.totalW > widest) widest = e.totalW
        element.w = widest + PAD_X * 2 + EDGE
        element.h = order.count { !it.leaving } * lineH
    }

    /** Syncs entries with the enabled set, sorts them, and gives each its row. */
    private fun rebuild(tr: Font) {
        val firstFrame = !started
        started = true
        val wanted = HashSet<Module>()
        for (module in ModuleManager.modules) {
            if (!module.enabled || !module.drawn) continue
            if (hideRender.value && module.category == Category.RENDER) continue
            wanted.add(module)
            val e = entries.getOrPut(module) { Entry(module).also { if (firstFrame || !animates()) it.shown = 1f } }
            e.leaving = false
        }
        for (e in entries.values) if (e.module !in wanted) e.leaving = true

        for (e in entries.values) {
            val name = if (lowercase.value) e.module.name.lowercase(Locale.ROOT) else e.module.name
            val suffix = if (info.value) e.module.infoOrNull()?.takeIf { it.isNotBlank() }?.let { if (lowercase.value) it.lowercase(Locale.ROOT) else it } ?: "" else ""
            if (name != e.text || suffix != e.suffix || e.measuredFor != SharpFonts.generation) {
                e.text = name
                e.suffix = suffix
                e.measuredFor = SharpFonts.generation
                e.textW = tr.fontWidth(name)
                e.totalW = e.textW + if (suffix.isEmpty()) 0 else tr.fontWidth(" $suffix")
            }
        }

        order.clear()
        order.addAll(entries.values)
        val topAnchored = element.anchorV == HudEditor.VAnchor.TOP
        when (sort.current) {
            SORT_ALPHA -> order.sortBy { it.text.lowercase(Locale.ROOT) }
            else -> if (topAnchored) order.sortByDescending { it.totalW } else order.sortBy { it.totalW }
        }
        // Rows go to the lines that stay; a leaving line keeps its place while it slides out.
        var row = 0
        for (e in order) {
            if (e.leaving) continue
            e.targetRow = row++
        }
    }

    private fun animates() = slide.value && animation.current != ANIM_NONE

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) {
        if (order.isEmpty()) return

        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0f else ((now - lastFrameNs) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameNs = now
        val step = if (animates()) 1f - exp(-MOTION_RATE * dt) else 1f

        val lineH = rowHeight(tr)
        val right = rightAligned
        val edgeX = if (right) element.x + element.w else element.x
        // In the part's own units, which are scaled about its top-left corner.
        val dodge = toastClearance() / element.scale
        val timeS = System.currentTimeMillis() / 1000.0
        val count = order.size

        val iterator = order.iterator()
        var index = 0
        val painted = ArrayList<Painted>(order.size)
        while (iterator.hasNext()) {
            val e = iterator.next()
            // Arrive, leave, and move to the row the sort gave it.
            val target = if (e.leaving) 0f else 1f
            e.shown = if (!animates()) target else approach(e.shown, target, dt / ENTER_SECONDS)
            if (e.leaving && e.shown <= 0.001f) {
                entries.remove(e.module)
                continue
            }
            val targetY = element.y + dodge + e.targetRow * lineH.toFloat()
            e.y = if (e.y.isNaN() || !animates()) targetY else e.y + (targetY - e.y) * step

            val eased = GlobalSettings.ease(e.shown)
            val slideBy =
                when (animation.current) {
                    ANIM_FADE, ANIM_NONE -> 0f
                    else -> (e.totalW + PAD_X * 2 + EDGE) * (1f - eased)
                }
            val alpha =
                when (animation.current) {
                    ANIM_NONE -> 1f
                    ANIM_FADE -> eased
                    else -> 0.35f + 0.65f * eased
                }

            val w = e.totalW + PAD_X * 2
            val left = if (right) edgeX - EDGE - w + slideBy.roundToInt() else edgeX + EDGE - slideBy.roundToInt()
            val top = e.y.roundToInt()
            val argb = colourFor(index, count, timeS)
            painted.add(Painted(e, left, top, w, argb, alpha))
            index++
        }

        // Backgrounds first, then the lines around them, as one GUI element; then text on top of both.
        Render2D.batch {
            if (background.value) {
                for (p in painted) {
                    Render2D.rect(context, p.left, p.top, p.left + p.w, p.top + lineH, Render2D.scaleAlpha((backgroundAlpha.value shl 24), p.alpha))
                }
            }
            if (line.current != LINE_NONE) drawLines(context, painted, lineH, right, edgeX)
        }

        for (p in painted) {
            val colour = Render2D.scaleAlpha(p.argb, p.alpha)
            val textY = p.top + (lineH - tr.lineHeight) / 2 + 1
            if (animation.current == ANIM_DASH && p.e.shown < 1f && !p.e.leaving) dashTrail(context, tr, p, textY, right)
            val x = p.left + PAD_X
            context.drawFontShadow(tr, p.e.text, x, textY, colour)
            if (p.e.suffix.isNotEmpty()) {
                context.drawFontShadow(tr, " ${p.e.suffix}", x + p.e.textW, textY, Render2D.scaleAlpha(SUFFIX, p.alpha))
            }
        }
    }

    /** How far a top-right list moves down so vanilla's toasts don't cover it, in screen units. */
    private fun toastClearance(): Float {
        if (HudEditor.editing() || !rightAligned || element.anchorV != HudEditor.VAnchor.TOP) return 0f
        if (NoRender.instance?.let { it.on(it.toasts) } == true) return 0f
        if (element.x + element.w * element.scale < mc.window.guiScaledWidth - TOAST_W) return 0f
        val slots = (mc.gui.toastManager() as ToastManagerAccessor).delicateOccupiedSlots().length()
        return (slots * TOAST_SLOT_H + TOAST_GAP - element.y).coerceAtLeast(0).toFloat()
    }

    private class Painted(
        val e: Entry,
        val left: Int,
        val top: Int,
        val w: Int,
        val argb: Int,
        val alpha: Float,
    )

    /** Side draws a bar on the anchored edge in each line's own colour, so the bar carries the list's gradient. */
    private fun drawLines(
        context: GuiGraphicsExtractor,
        painted: List<Painted>,
        lineH: Int,
        right: Boolean,
        edgeX: Int,
    ) {
        for ((i, p) in painted.withIndex()) {
            val colour = Render2D.scaleAlpha(p.argb, p.alpha)
            val barX = if (right) edgeX - EDGE else edgeX
            Render2D.rect(context, barX, p.top, barX + EDGE, p.top + lineH, colour)
            if (line.current != LINE_OUTLINE) continue

            val freeX = if (right) p.left - 1 else p.left + p.w
            Render2D.rect(context, freeX, p.top, freeX + 1, p.top + lineH, colour)

            // The step to the line above (or a cap on the first line).
            val above = painted.getOrNull(i - 1)
            val aboveFree = when {
                above == null -> if (right) edgeX - EDGE else edgeX + EDGE
                right -> above.left - 1
                else -> above.left + above.w
            }
            val (a, b) = if (freeX < aboveFree) freeX to aboveFree + 1 else aboveFree to freeX + 1
            Render2D.rect(context, a, p.top - 1, b, p.top, colour)

            // The last line closes the outline underneath.
            if (i == painted.size - 1) {
                val (c, d) = if (right) freeX to edgeX else edgeX to freeX + 1
                Render2D.rect(context, c, p.top + lineH, d, p.top + lineH + 1, colour)
            }
        }
    }

    /** The existing Delicate dash: fading copies trailing the line as it slides in. */
    private fun dashTrail(
        context: GuiGraphicsExtractor,
        tr: Font,
        p: Painted,
        textY: Int,
        right: Boolean,
    ) {
        for (g in 1..DASH_GHOSTS) {
            val behind = g * DASH_SPACING * (1f - p.e.shown)
            val ghostX = p.left + PAD_X + (if (right) behind else -behind).roundToInt()
            val ghostAlpha = (1f - g.toFloat() / (DASH_GHOSTS + 1)) * 0.5f * (1f - p.e.shown)
            if (ghostAlpha > 0.02f) context.drawFontShadow(tr, p.e.text, ghostX, textY, Render2D.scaleAlpha(p.argb, ghostAlpha))
        }
    }

    private fun colourFor(
        index: Int,
        count: Int,
        timeS: Double,
    ): Int {
        val base = colour.value.argb
        return when (mode.current) {
            MODE_STATIC -> base

            MODE_WAVE -> {
                val t = (sin(timeS * waveSpeed.value + index * waveSpread.value).toFloat() + 1f) / 2f
                Render2D.lerpArgb(base, colourB.value.argb, t)
            }

            MODE_RAINBOW -> {
                val hue = ((timeS * waveSpeed.value * 0.1 + index * waveSpread.value * 0.08) % 1.0).toFloat()
                (0xFF shl 24) or (Color.HSBtoRGB(hue, 0.6f, 1f) and 0xFFFFFF)
            }

            else -> crystal(base, index, count, timeS)
        }
    }

    /**
     * Delicate's own style: the colour lightens down the list, with a glint running top to bottom every few seconds.
     */
    private fun crystal(
        base: Int,
        index: Int,
        count: Int,
        timeS: Double,
    ): Int {
        val depth = if (count <= 1) 0f else index / (count - 1f)
        val shaded = Render2D.lerpArgb(base, WHITE, CRYSTAL_TINT * depth)
        // The glint's position runs past both ends so it enters and leaves off the list.
        val period = GLINT_PERIOD / waveSpeed.value.coerceAtLeast(0.1f)
        val phase = ((timeS % period) / period).toFloat() * (count + GLINT_WIDTH * 2) - GLINT_WIDTH
        val distance = abs(index - phase)
        val glint = (1f - distance / GLINT_WIDTH).coerceIn(0f, 1f)
        return Render2D.lerpArgb(shaded, WHITE, GLINT_STRENGTH * glint * glint)
    }

    private fun rowHeight(tr: Font) = tr.lineHeight + 2

    private fun approach(
        current: Float,
        target: Float,
        by: Float,
    ): Float = if (current < target) minOf(target, current + by) else maxOf(target, current - by)

    private companion object {
        const val MODE_CRYSTAL = "Crystal"
        const val MODE_STATIC = "Static"
        const val MODE_WAVE = "Wave"
        const val MODE_RAINBOW = "Rainbow"

        const val LINE_SIDE = "Side"
        const val LINE_OUTLINE = "Outline"
        const val LINE_NONE = "None"

        const val SORT_WIDTH = "Width"
        const val SORT_ALPHA = "A-Z"

        const val ANIM_SLIDE = "Slide"
        const val ANIM_DASH = "Dash"
        const val ANIM_FADE = "Fade"
        const val ANIM_NONE = "None"

        /** Space each side of the text inside its strip, and the width of the side bar. */
        const val PAD_X = 2
        const val EDGE = 2

        const val ENTER_SECONDS = 0.22f

        /** Vanilla's narrowest toast and the height of one toast row. */
        const val TOAST_W = 160
        const val TOAST_SLOT_H = 32
        const val TOAST_GAP = 2

        /** How quickly a line closes on its new row when the list re-sorts, per second. */
        const val MOTION_RATE = 14f

        const val DASH_GHOSTS = 4
        const val DASH_SPACING = 14f

        const val WHITE = 0xFFFFFFFF.toInt()
        const val SUFFIX = 0xFFA0A0A8.toInt()

        /** How much lighter the last line is than the first in Crystal mode. */
        const val CRYSTAL_TINT = 0.35f
        const val GLINT_PERIOD = 4.0
        const val GLINT_WIDTH = 2.5f
        const val GLINT_STRENGTH = 0.45f
    }
}
