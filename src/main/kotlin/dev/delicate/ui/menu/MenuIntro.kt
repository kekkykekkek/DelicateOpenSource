package dev.delicate.ui.menu

import dev.delicate.DelicateMod
import dev.delicate.config.GlobalSettings
import dev.delicate.config.GlobalSettings.IntroStyle
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.GuiPipeline
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.core.Holder
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The logo animation the main menu opens with, in the style picked under Global Settings (Intro),
 * and again whenever the logo is clicked.
 */
internal class MenuIntro private constructor(
    private val style: IntroStyle,
    private val sound: Boolean,
    private val waitForLoading: Boolean,
) {
    /** Where the menu draws its logo, in GUI pixels. */
    class Slot(
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
    )

    /** System.nanoTime() when the animation began, or -1 while it waits for the loading screen. */
    private var startedAt = -1L

    /** Which of the style's two sound cues have played. */
    private val cued = BooleanArray(2)

    private fun time(): Float = if (startedAt < 0) 0f else (System.nanoTime() - startedAt) / 1.0e9f

    val finished: Boolean get() = startedAt >= 0 && time() >= END

    /** The System.nanoTime() at which the menu's own rows should start coming in: part way through the glide. */
    fun rowsStartAt(): Long = if (startedAt < 0) Long.MAX_VALUE else startedAt + ((REST + HOLD + 0.25f) * 1.0e9f).toLong()

    /** Jumps to the glide, skipping whatever is left of the animation. */
    fun skip() {
        if (startedAt < 0 || time() < REST + HOLD) startedAt = System.nanoTime() - ((REST + HOLD) * 1.0e9f).toLong()
        cued.fill(true)
    }

    /** Draws the intro over the whole screen, above the menu. */
    fun render(
        ctx: GuiGraphicsExtractor,
        width: Int,
        height: Int,
        slot: Slot?,
    ) {
        if (startedAt < 0 && !(waitForLoading && DelicateMod.mc.gui.overlay() != null)) startedAt = System.nanoTime()
        ctx.nextStratum()
        val t = time()

        val back = 1f - smooth(span(t, REST + HOLD + 0.1f, GLIDE - 0.1f))
        val bg = GlobalSettings.backgroundColor
        if (back > 0.004f) {
            ctx.fill(0, 0, width, height, argb(back, bg.rgb))
            val r = max(width, height) * 0.55f
            sprite(ctx, IntroAtlas.GLOW, width / 2f, height / 2f, 2 * r, 2 * r, 0.42f * back, ACCENT)
        }
        if (startedAt < 0) return

        // From the middle of the screen, 62% of its width across, to the menu's logo.
        val unit0 = width * 0.62f / IntroAtlas.ART_W
        val ox0 = (width - IntroAtlas.ART_W * unit0) / 2f
        val oy0 = (height - IntroAtlas.ART_H * unit0) / 2f
        val glide = inOutCubic(span(t, REST + HOLD, GLIDE))
        var unit = unit0
        var ox = ox0
        var oy = oy0
        if (slot != null) {
            val unitM = (IntroAtlas.LOGO_UNIT_X * slot.w / MenuTextures.LOGO_W + IntroAtlas.LOGO_UNIT_Y * slot.h / MenuTextures.LOGO_H) / 2f
            unit = lerp(unit0, unitM, glide)
            ox = lerp(ox0, slot.x + IntroAtlas.LOGO_ART_X * slot.w / MenuTextures.LOGO_W, glide)
            oy = lerp(oy0, slot.y + IntroAtlas.LOGO_ART_Y * slot.h / MenuTextures.LOGO_H, glide)
        }

        // During the glide the pieces hand over to the menu's texture, which has its shadow.
        val handover = if (slot == null) 0f else span(glide, 0.15f, 0.45f)
        val pen = Pen(ctx, ox, oy, unit, if (slot == null) 1f - glide else 1f - handover)
        val at = min(t, REST)
        when (style) {
            IntroStyle.FLY_IN -> flyIn(pen, at)
            IntroStyle.FORGE -> forge(pen, at)
            IntroStyle.DROP -> drop(pen, at)
            IntroStyle.GLINT -> glint(pen, at)
            IntroStyle.OFF -> {}
        }
        if (handover > 0f) drawMenuLogo(ctx, ox, oy, unit, handover)
        playCues(t)
    }

    private fun drawMenuLogo(
        ctx: GuiGraphicsExtractor,
        ox: Float,
        oy: Float,
        unit: Float,
        alpha: Float,
    ) {
        val sx = unit / IntroAtlas.LOGO_UNIT_X
        val sy = unit / IntroAtlas.LOGO_UNIT_Y
        val pose = ctx.pose()
        pose.pushMatrix()
        pose.translate(ox - IntroAtlas.LOGO_ART_X * sx, oy - IntroAtlas.LOGO_ART_Y * sy)
        pose.scale(sx, sy)
        ctx.blit(
            GuiPipeline.TEXTURED,
            MenuTextures.LOGO,
            0,
            0,
            0f,
            0f,
            MenuTextures.LOGO_W,
            MenuTextures.LOGO_H,
            MenuTextures.LOGO_W,
            MenuTextures.LOGO_H,
            MenuTextures.LOGO_W,
            MenuTextures.LOGO_H,
            argb(alpha, 0xFFFFFF),
        )
        pose.popMatrix()
    }

    private fun playCues(t: Float) {
        val (hit, sparkle) =
            when (style) {
                IntroStyle.FLY_IN -> 0.82f to 1.02f
                IntroStyle.FORGE -> 0.95f to 1.42f
                IntroStyle.DROP -> 0.8f to 1.02f
                IntroStyle.GLINT -> -1f to 1.35f
                IntroStyle.OFF -> return
            }
        if (!cued[0] && t >= hit) {
            cued[0] = true
            if (hit >= 0f) play(SoundEvents.AMETHYST_CLUSTER.placeSound().orElseThrow().value(), 1.0f, 0.9f)
        }
        if (!cued[1] && t >= sparkle) {
            cued[1] = true
            play(SoundEvents.AMETHYST_BLOCK_CHIME, 1.35f, 0.7f)
        }
    }

    private fun play(
        event: SoundEvent,
        pitch: Float,
        volume: Float,
    ) {
        if (sound) DelicateMod.mc.soundManager.play(SimpleSoundInstance.forUI(Holder.direct(event), pitch, volume))
    }

    // ---- the styles ----

    /** The D shoots in from off the left edge and knocks into place, sending a ripple through the letters. */
    private fun flyIn(
        p: Pen,
        t: Float,
    ) {
        val hit = 0.82f
        val d = IntroAtlas.D
        val a = t - hit
        val contactX = d.x + d.uw + 1.5f
        val contactY = d.y + d.uh * 0.62f
        if (a > 0f) {
            p.glow(contactX, contactY, 30f, LAVENDER, 0.85f * exp(-7f * a))
            val r = span(a, 0f, 0.5f)
            p.ring(contactX, contactY, 4f + 40f * outCubic(r), RING_LIGHT, 1.1f * (1f - r))
        }
        p.sweep(span(t, 1.62f, 0.7f), front = false)
        IntroAtlas.LETTERS.forEachIndexed { i, letter ->
            val u = outCubic(span(t, 0.05f + 0.04f * i, 0.4f))
            val push = 2.8f * 0.9f.pow(i) * spring(t - hit - 0.03f * i, 3.0f, 6.5f)
            p.piece(letter, dx = push, dy = 5f * (1f - u), alpha = u)
        }
        val start = -(p.ox / p.unit) - d.uw - 12f
        val fly = span(t, 0.46f, hit - 0.46f)
        if (a < 0f) {
            if (fly > 0f) {
                val x = start * (1f - fly)
                SPEED_LINES.forEachIndexed { j, line ->
                    val y = d.y + d.uh * (0.12f + 0.76f * j / 6f) + line.jitter
                    p.streak(d.x + x + 4f, y, line.length * min(1f, fly * 3f), line.thickness, line.colour, 0.75f)
                }
                for (j in 8 downTo 1) {
                    val f = span(t - 0.006f * j, 0.46f, hit - 0.46f)
                    if (f > 0f) p.piece(d, dx = start * (1f - f), rot = -10f * (1f - f), alpha = 0.16f * (1f - j / 9f))
                }
                p.piece(d, dx = x, rot = -10f * (1f - fly))
            }
        } else {
            val q = exp(-9f * a) * cos(TAU * 3.2f * a)
            p.piece(d, dx = 1.6f * spring(a, 3.4f, 7.5f), sx = 1f - 0.13f * q, sy = 1f + 0.09f * q, px = d.x + d.uw, py = d.y + d.uh)
            p.shards(contactX - 2f, contactY, a, seed = 7, count = 18, speed = 85f, from = 95f, to = 265f, gravity = 140f, life = 0.7f, size = 2.4f)
        }
        sparklePop(p, t, 1.02f)
        clientIn(p, t, 1.2f)
        p.sweep(span(t, 1.62f, 0.7f), front = true)
    }

    /** The D's six facets fly in from all around and lock together with a flash; the word rises beside it. */
    private fun forge(
        p: Pen,
        t: Float,
    ) {
        val locked = 0.95f
        val d = IntroAtlas.D
        p.ox += (IntroAtlas.ART_W / 2f - d.cx) * (1f - outCubic(span(t, 1.0f, 0.7f))) * p.unit
        val a = t - locked
        if (a > 0f) p.glow(d.cx, d.cy, 42f, LAVENDER, 0.9f * exp(-6f * a))
        p.sweep(span(t, 1.78f, 0.7f), front = false)
        if (a < 0f) {
            FORGE_ORDER.forEachIndexed { n, i ->
                val (angle, dist, spin) = FORGE_FACETS[i]
                val start = 0.08f + 0.07f * n
                val e = outExpo(span(t, start, 0.55f))
                val rad = angle * DEG
                p.piece(
                    IntroAtlas.FACETS[i],
                    dx = cos(rad) * dist * (1f - e),
                    dy = -sin(rad) * dist * (1f - e) * 0.6f,
                    rot = spin * (1f - e),
                    scale = 0.45f + 0.55f * e,
                    alpha = outCubic(span(t, start, 0.18f)),
                )
            }
        } else {
            // Whole from here on, so no hairline shows where the facets meet.
            p.piece(d)
            p.piece(IntroAtlas.D_WHITE, scale = 1f + 0.05f * exp(-8f * a), alpha = 0.9f * exp(-6f * a))
        }
        if (t > 1.02f) {
            p.clipAbove(IntroAtlas.BASELINE + 0.8f) {
                IntroAtlas.LETTERS.forEachIndexed { i, letter ->
                    val u = span(t, 1.02f + 0.05f * i, 0.5f)
                    if (u > 0f) p.piece(letter, dy = (1f - outBack(u, 1.2f)) * 36f)
                }
            }
        }
        sparklePop(p, t, 1.42f)
        clientIn(p, t, 1.55f)
        p.sweep(span(t, 1.78f, 0.7f), front = true)
    }

    /** The D drops in like a placed block: a thud, a burst of crystal bits, a little shake, and the letters hop. */
    private fun drop(
        p: Pen,
        t: Float,
    ) {
        val hit = 0.8f
        val d = IntroAtlas.D
        val a = t - hit
        val footX = d.cx
        val footY = d.y + d.uh
        if (a > 0f) {
            val amp = 7f / 6f * exp(-11f * a)
            p.ox += amp * sin(a * 71f) * p.unit
            p.oy += amp * cos(a * 53f) * p.unit
            p.glow(footX, footY, 34f, FACET_MID, 0.55f * exp(-8f * a))
        }
        p.sweep(span(t, 1.6f, 0.7f), front = false)
        IntroAtlas.LETTERS.forEachIndexed { i, letter ->
            val u = outCubic(span(t, 0.05f + 0.04f * i, 0.4f))
            val hop = span(t, hit + 0.035f * i, 0.3f)
            val dy = if (hop > 0f && hop < 1f) -5.5f * 0.86f.pow(i) * sin(PI.toFloat() * hop) else 0f
            p.piece(letter, dy = dy + 5f * (1f - u), alpha = u)
        }
        val start = -(p.oy / p.unit) - d.uh - 10f
        val fall = span(t, 0.42f, hit - 0.42f)
        if (a < 0f) {
            if (fall > 0f) p.piece(d, dy = start * (1f - fall * fall), rot = 8f * (1f - fall))
        } else {
            val q = exp(-10f * a) * cos(TAU * 2.6f * a)
            p.piece(d, sx = 1f + 0.14f * q, sy = 1f - 0.17f * q, px = d.cx, py = footY)
            p.shards(footX - 8f, footY - 1f, a, seed = 3, count = 14, speed = 75f, from = 100f, to = 175f, gravity = 210f, life = 0.75f, size = 2.8f)
            p.shards(footX + 8f, footY - 1f, a, seed = 4, count = 14, speed = 75f, from = 5f, to = 80f, gravity = 210f, life = 0.75f, size = 2.8f)
        }
        sparklePop(p, t, 1.02f)
        clientIn(p, t, 1.18f)
        p.sweep(span(t, 1.6f, 0.7f), front = true)
    }

    /** The quiet one: the logo rises out of a soft glow, a band of light crosses it, and the sparkle flares. */
    private fun glint(
        p: Pen,
        t: Float,
    ) {
        val u = span(t, 0f, 1f)
        val e = outCubic(u)
        val s = 1.07f - 0.07f * outExpo(u)
        p.glow(IntroAtlas.ART_W * 0.45f, IntroAtlas.ART_H * 0.45f, 95f, ACCENT, 0.5f * (1f - e) * min(1f, t / 0.25f))
        p.sweep(span(t, 0.95f, 0.8f), front = false, strength = 0.75f)
        p.piece(IntroAtlas.D, scale = s, alpha = e, px = IntroAtlas.ART_W / 2f, py = IntroAtlas.ART_H / 2f)
        IntroAtlas.LETTERS.forEach { p.piece(it, scale = s, alpha = e, px = IntroAtlas.ART_W / 2f, py = IntroAtlas.ART_H / 2f) }
        clientIn(p, t, 0.75f)
        p.sweep(span(t, 0.95f, 0.8f), front = true, strength = 0.75f)
        sparklePop(p, t, 1.35f)
    }

    private fun sparklePop(
        p: Pen,
        t: Float,
        start: Float,
    ) {
        val u = span(t, start, 0.55f)
        if (u <= 0f) return
        val sp = IntroAtlas.SPARKLE
        val flare = span(t, start, 0.4f)
        if (flare < 1f) p.glow(sp.cx, sp.cy, 9f, SPARKLE_LIGHT, 0.55f * (1f - flare))
        p.piece(sp, rot = 90f * outCubic(u), scale = pop(u))
        if (flare < 1f) {
            // A long thin cross of light as it lands.
            p.piece(sp, sx = 4.2f * outCubic(flare), sy = 0.22f, alpha = 0.8f * (1f - flare))
            p.piece(sp, sx = 0.22f, sy = 3.2f * outCubic(flare), alpha = 0.8f * (1f - flare))
        }
    }

    private fun clientIn(
        p: Pen,
        t: Float,
        start: Float,
    ) {
        val u = outCubic(span(t, start, 0.55f))
        p.piece(IntroAtlas.CLIENT, dx = 7f * (1f - u), alpha = u)
    }

    /** Draws atlas pieces in logo units: unit (0, 0) at ([ox], [oy]) on screen, [unit] GUI pixels each. */
    private class Pen(
        val ctx: GuiGraphicsExtractor,
        var ox: Float,
        var oy: Float,
        val unit: Float,
        val fade: Float,
    ) {
        /**
         * A piece moved by ([dx], [dy]) units, turned [rot] degrees and scaled about ([px], [py]),
         * its own centre unless given, and faded to [alpha].
         */
        fun piece(
            piece: IntroAtlas.Piece,
            dx: Float = 0f,
            dy: Float = 0f,
            rot: Float = 0f,
            scale: Float = 1f,
            sx: Float = 1f,
            sy: Float = 1f,
            alpha: Float = 1f,
            px: Float = piece.cx,
            py: Float = piece.cy,
            rgb: Int = 0xFFFFFF,
        ) {
            val a = alpha * fade
            val kx = scale * sx
            val ky = scale * sy
            if (a <= 0.004f || abs(kx) < 1e-4f || abs(ky) < 1e-4f) return
            val pose = ctx.pose()
            pose.pushMatrix()
            pose.translate(ox + (px + dx) * unit, oy + (py + dy) * unit)
            if (rot != 0f) pose.rotate(rot * DEG)
            pose.scale(kx * unit / piece.k, ky * unit / piece.k)
            pose.translate((piece.x - px) * piece.k, (piece.y - py) * piece.k)
            blitPiece(ctx, piece, a, rgb)
            pose.popMatrix()
        }

        fun glow(
            ux: Float,
            uy: Float,
            radius: Float,
            rgb: Int,
            strength: Float,
        ) = sprite(ctx, IntroAtlas.GLOW, ox + ux * unit, oy + uy * unit, 2 * radius * unit, 2 * radius * unit, strength * fade, rgb)

        /** A thin ring, a shockwave, of [radius] units; the ring sprite is drawn at 44% of its width. */
        fun ring(
            ux: Float,
            uy: Float,
            radius: Float,
            rgb: Int,
            strength: Float,
        ) = sprite(ctx, IntroAtlas.RING, ox + ux * unit, oy + uy * unit, radius / 0.44f * unit, radius / 0.44f * unit, strength * fade, rgb)

        /** A line ending at ([x1], [y]) that fades out towards its left end. */
        fun streak(
            x1: Float,
            y: Float,
            length: Float,
            thickness: Float,
            rgb: Int,
            alpha: Float,
        ) = sprite(ctx, IntroAtlas.STREAK, ox + (x1 - length / 2f) * unit, oy + y * unit, length * unit, 2f * thickness * unit, alpha * fade, rgb)

        /** Little crystal squares thrown out from ([ux], [uy]), [t] seconds after the throw. */
        fun shards(
            ux: Float,
            uy: Float,
            t: Float,
            seed: Long,
            count: Int,
            speed: Float,
            from: Float,
            to: Float,
            gravity: Float,
            life: Float,
            size: Float,
        ) {
            if (t <= 0f || t >= life) return
            val rnd = Random(seed)
            val fadeOut = (1f - t / life).pow(1.4f) * fade
            repeat(count) {
                val angle = (from + rnd.nextFloat() * (to - from)) * DEG
                val v = speed * (0.45f + 0.55f * rnd.nextFloat())
                val s = size * (0.6f + 0.65f * rnd.nextFloat()) * (1f - 0.5f * t / life)
                val colour = SHARD_COLOURS[rnd.nextInt(SHARD_COLOURS.size)]
                val x = ux + cos(angle) * v * t
                val y = uy - sin(angle) * v * t + 0.5f * gravity * t * t
                val pose = ctx.pose()
                pose.pushMatrix()
                pose.translate(ox + x * unit, oy + y * unit)
                pose.scale(s * unit / 2f, s * unit / 2f)
                ctx.fill(-1, -1, 1, 1, argb(fadeOut, colour))
                pose.popMatrix()
            }
        }

        /** Runs [draw] with everything below [baseline] (in logo units) cut off. */
        fun clipAbove(
            baseline: Float,
            draw: () -> Unit,
        ) {
            ctx.enableScissor(0, 0, ctx.guiWidth(), (oy + baseline * unit).toInt())
            draw()
            ctx.disableScissor()
        }

        /** A slanted band of light crossing the logo as [u] goes 0 to 1. Behind the logo it is a glow around the letters. */
        fun sweep(
            u: Float,
            front: Boolean,
            strength: Float = 0.62f,
        ) {
            if (u <= 0f || u >= 1f) return
            val width = 14f
            val tilt = 0.36f
            val top = -4f
            val bottom = IntroAtlas.ART_H + 4f
            val centre = -width - (bottom - top) * tilt + (IntroAtlas.ART_W + 2 * width + (bottom - top) * tilt) * outCubic(u)
            val slices = 12
            for (j in 0 until slices) {
                val y0 = top + (bottom - top) * j / slices
                val y1 = top + (bottom - top) * (j + 1) / slices
                val x = centre + tilt * (bottom - (y0 + y1) / 2f)
                for ((share, alpha) in BAND) {
                    val left = (ox + (x - width * share / 2f) * unit).toInt()
                    val right = (ox + (x + width * share / 2f) * unit).toInt()
                    val upper = (oy + y0 * unit).toInt()
                    val lower = (oy + y1 * unit).toInt()
                    if (right <= left || lower <= upper) continue
                    ctx.enableScissor(left, upper, right, lower)
                    if (front) {
                        piece(IntroAtlas.D_WHITE, alpha = alpha * strength * 0.55f)
                    } else {
                        piece(IntroAtlas.BLOOM, alpha = alpha * strength * 1.3f, rgb = LAVENDER)
                    }
                    ctx.disableScissor()
                }
            }
        }
    }

    private data class SpeedLine(
        val jitter: Float,
        val length: Float,
        val thickness: Float,
        val colour: Int,
    )

    companion object {
        /** Seconds until the logo is whole and still, how long it then holds, and how long it takes to glide home. */
        private const val REST = 2.5f
        private const val HOLD = 0.3f
        private const val GLIDE = 0.8f
        private const val END = REST + HOLD + GLIDE

        private const val TAU = (2 * PI).toFloat()
        private const val DEG = (PI / 180).toFloat()

        private const val ACCENT = 0x7744FF
        private const val LAVENDER = 0xB39AFF
        private const val FACET_MID = 0x9068FF
        private const val RING_LIGHT = 0xC9B6FF
        private const val SPARKLE_LIGHT = 0xE6DDFF
        private val SHARD_COLOURS = intArrayOf(0xB39AFF, 0x9B78FF, 0x9068FF, 0x7744FF, 0x5E35D9, 0x4827A8)

        /** Forge: the order the facets set off in, and where each starts (direction in degrees, distance in units) and how far it has turned. */
        private val FORGE_ORDER = intArrayOf(2, 5, 0, 3, 1, 4)
        private val FORGE_FACETS =
            listOf(
                Triple(42.0f, 73.3f, 155.6f),
                Triple(93.5f, 85.9f, -208.5f),
                Triple(155.9f, 89.6f, 189.7f),
                Triple(218.9f, 101.2f, -205.5f),
                Triple(287.0f, 72.2f, -160.9f),
                Triple(348.5f, 76.6f, 209.3f),
            )

        /** Fly In: the speed lines behind the D. */
        private val SPEED_LINES =
            listOf(
                SpeedLine(0.37f, 77.1f, 0.98f, 0x4827A8),
                SpeedLine(0.46f, 66.5f, 1.0f, 0x9B78FF),
                SpeedLine(0.45f, 85.0f, 0.57f, 0x7744FF),
                SpeedLine(1.11f, 59.0f, 0.56f, 0x9B78FF),
                SpeedLine(-1.46f, 50.8f, 0.67f, 0x7744FF),
                SpeedLine(-1.02f, 79.9f, 0.58f, 0x5E35D9),
                SpeedLine(-0.17f, 46.6f, 1.08f, 0xB39AFF),
            )

        /** The sweep's nested bands: share of its width, and opacity. */
        private val BAND = listOf(1f to 0.3f, 0.6f to 0.35f, 0.3f to 0.4f)

        private var playedThisLaunch = false

        /** The intro to open the game with, or null once it has played, or when it is switched off. */
        fun atStartup(): MenuIntro? {
            if (playedThisLaunch || GlobalSettings.intro == IntroStyle.OFF) return null
            playedThisLaunch = true
            return MenuIntro(GlobalSettings.intro, GlobalSettings.introSound, waitForLoading = true)
        }

        /** The intro again, straight away, for a click on the logo; null when it is switched off. */
        fun replay(): MenuIntro? {
            if (GlobalSettings.intro == IntroStyle.OFF) return null
            return MenuIntro(GlobalSettings.intro, GlobalSettings.introSound, waitForLoading = false)
        }

        private val IntroAtlas.Piece.uw: Float get() = w / k
        private val IntroAtlas.Piece.uh: Float get() = h / k

        private fun blitPiece(
            ctx: GuiGraphicsExtractor,
            piece: IntroAtlas.Piece,
            alpha: Float,
            rgb: Int,
        ) {
            ctx.blit(
                GuiPipeline.TEXTURED,
                IntroAtlas.TEXTURE,
                0,
                0,
                piece.u.toFloat(),
                piece.v.toFloat(),
                piece.w,
                piece.h,
                piece.w,
                piece.h,
                IntroAtlas.WIDTH,
                IntroAtlas.HEIGHT,
                argb(alpha, rgb),
            )
        }

        /** A sprite centred on ([x], [y]) in GUI pixels, [w] by [h] pixels. */
        private fun sprite(
            ctx: GuiGraphicsExtractor,
            piece: IntroAtlas.Piece,
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            alpha: Float,
            rgb: Int,
        ) {
            if (alpha <= 0.004f || w <= 0f || h <= 0f) return
            val pose = ctx.pose()
            pose.pushMatrix()
            pose.translate(x, y)
            pose.scale(w / piece.w, h / piece.h)
            pose.translate(-piece.w / 2f, -piece.h / 2f)
            blitPiece(ctx, piece, alpha, rgb)
            pose.popMatrix()
        }

        private fun argb(
            alpha: Float,
            rgb: Int,
        ): Int = ((alpha.coerceIn(0f, 1f) * 255f).toInt() shl 24) or (rgb and 0xFFFFFF)

        private fun lerp(
            a: Float,
            b: Float,
            t: Float,
        ) = a + (b - a) * t

        /** 0..1 progress through the [length] seconds from [start]. */
        private fun span(
            t: Float,
            start: Float,
            length: Float,
        ) = ((t - start) / length).coerceIn(0f, 1f)

        private fun outCubic(x: Float) = 1f - (1f - x).pow(3)

        private fun outExpo(x: Float) = if (x >= 1f) 1f else 1f - 2f.pow(-10f * x)

        private fun inOutCubic(x: Float) = if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).pow(3) / 2f

        private fun smooth(x: Float) = x * x * (3f - 2f * x)

        private fun outBack(
            x: Float,
            s: Float,
        ): Float {
            val y = x - 1f
            return 1f + (s + 1f) * y * y * y + s * y * y
        }

        /** A damped wobble after a kick at t = 0: 0 at the kick and at rest. */
        private fun spring(
            t: Float,
            freq: Float,
            damp: Float,
        ) = if (t <= 0f) 0f else exp(-damp * t) * sin(TAU * freq * t)

        /** 0 to 1 with an overshoot, for the sparkle. */
        private fun pop(x: Float) = if (x <= 0f) 0f else outBack(x.coerceIn(0f, 1f), 2.6f)
    }
}
