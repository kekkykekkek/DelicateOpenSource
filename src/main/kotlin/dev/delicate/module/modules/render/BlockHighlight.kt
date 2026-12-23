package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.mixin.accessor.MultiPlayerGameModeAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle
import dev.delicate.render.ColorMath
import dev.delicate.render.DrawScope
import dev.delicate.render.FrameClock
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/** The block you are looking at, drawn properly. */
class BlockHighlight :
    Module(
        name = "BlockHighlight",
        description = "Replaces the vanilla block outline with a coloured, animated one",
        category = Category.RENDER,
    ) {
    val hideVanilla = bool("Hide Vanilla", "Hide Minecraft's black outline", true)

    val shapeOverride = enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for this box, or the client's own")

    val expand = float("Expand", "Push the box out past the block's faces", 0.006f, 0f, 0.05f)

    val smooth = bool("Smooth", "Slide the highlight from one block to the next", true)
    val smoothSpeed = float("Smooth Speed", "How quickly it catches up", 0.45f, 0.1f, 1f).visibleWhen { smooth.value }
    val pulse = bool("Pulse", "Breathe the outline's brightness", false)

    val progress = bool("Break Progress", "Raise the fill as a block breaks", true)
    val highlightColor = color("Color", default = ModColor(150, 110, 255, 255))
    val breakColor = color("Break Color", default = ModColor(255, 105, 105, 255)).visibleWhen { progress.value }

    /** The box being drawn, chased toward the block actually under the crosshair. */
    private var shown: AABB? = null
    private var lastPos: BlockPos? = null
    private var alpha = 0f

    /** Fade and slide are driven by elapsed time, so they settle the same at any frame rate. */
    private val clock = FrameClock()

    override fun onEnable() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            render(event)
        }
    }

    override fun onDisable() = reset()

    override fun onReset(reason: ResetReason) = reset()

    private fun reset() {
        shown = null
        lastPos = null
        alpha = 0f
        clock.reset()
    }

    /** True while the module is on and wants vanilla's outline gone; read from the mixin. */
    fun hidesVanillaOutline(): Boolean = enabled && hideVanilla.value

    private fun render(event: RenderWorldEvent) {
        val world = mc.level ?: return
        val hit = mc.hitResult as? BlockHitResult
        val target = if (hit != null && hit.type == HitResult.Type.BLOCK) hit.blockPos else null

        clock.tick()

        // Fade out rather than blink out when the crosshair leaves a block.
        if (target == null) {
            alpha = clock.approach(alpha, 0f, FADE_OUT_RATE)
            lastPos = null
            if (alpha <= 0.01f) {
                shown = null
                return
            }
        } else {
            alpha = clock.approach(alpha, 1f, FADE_IN_RATE)

            val state = world.getBlockState(target)
            val shape = state.getShape(world, target)
            val box = if (shape.isEmpty) AABB(target) else shape.bounds().move(target)

            shown =
                when {
                    !smooth.value || lastPos == null -> box

                    // A jump across the world is not a slide; only chase a neighbour.
                    lastPos!!.distSqr(target) > SLIDE_LIMIT_SQ -> box

                    else -> lerp(shown ?: box, box, smoothSpeed.value)
                }
            lastPos = target
        }

        val box = shown ?: return
        val grown = box.inflate(expand.value.toDouble())
        val breaking = breakProgress()

        event.ctx.draw { paint(this, grown, breaking) }
    }

    private fun paint(
        scope: DrawScope,
        box: AABB,
        breaking: Float,
    ) {
        val base = highlightColor.value
        val tintTo = breakColor.value
        // Toward the break colour as the block gives way, so the last moments read red.
        val mix = if (progress.value) breaking else 0f

        val rgb =
            (ColorMath.channel(base.r, tintTo.r, mix) shl 16) or
                (ColorMath.channel(base.g, tintTo.g, mix) shl 8) or
                ColorMath.channel(base.b, tintTo.b, mix)

        val strength = alpha * pulseFactor() * (base.a / 255f)
        val shape = BoxStyle.shapeFor(shapeOverride.value)

        val drawn =
            if (progress.value && breaking > 0f) {
                AABB(box.minX, box.minY, box.minZ, box.maxX, box.minY + (box.maxY - box.minY) * breaking, box.maxZ)
            } else {
                box
            }

        BoxStyle.draw(scope, drawn, rgb, strength, shape)
    }

    /** 0 when nothing is being mined, otherwise how far along the break is. */
    private fun breakProgress(): Float {
        if (!progress.value) return 0f
        val gameMode = mc.gameMode ?: return 0f
        if (!gameMode.isDestroying) return 0f
        return (gameMode as MultiPlayerGameModeAccessor).delicateDestroyProgress().coerceIn(0f, 1f)
    }

    private fun pulseFactor(): Float {
        if (!pulse.value) return 1f
        val seconds = (System.nanoTime() % 4_000_000_000L) / 1.0e9
        return 0.78f + 0.22f * (0.5f + 0.5f * sin(seconds * Math.PI).toFloat())
    }

    private fun lerp(
        from: AABB,
        to: AABB,
        t: Float,
    ): AABB {
        // Snap once the gap is negligible, so the box never creeps forever.
        if (abs(from.minX - to.minX) + abs(from.minY - to.minY) + abs(from.minZ - to.minZ) < SNAP) return to

        val f = 1.0 - (1.0 - t.toDouble().coerceIn(0.0, 1.0)).pow(clock.delta.toDouble() * REFERENCE_FPS)
        return AABB(
            from.minX + (to.minX - from.minX) * f,
            from.minY + (to.minY - from.minY) * f,
            from.minZ + (to.minZ - from.minZ) * f,
            from.maxX + (to.maxX - from.maxX) * f,
            from.maxY + (to.maxY - from.maxY) * f,
            from.maxZ + (to.maxZ - from.maxZ) * f,
        )
    }

    private companion object {
        /** Beyond a few blocks the highlight cuts instead of sliding across the world. */
        const val SLIDE_LIMIT_SQ = 36.0
        const val SNAP = 0.01

        /** The frame rate the per-frame fractions were tuned at. */
        const val REFERENCE_FPS = 60.0

        /** 0.25 per frame at 60 Hz, as a rate for [FrameClock.approach]: -ln(0.75) * 60. */
        const val FADE_OUT_RATE = 17.3f

        /** 0.35 per frame at 60 Hz: -ln(0.65) * 60. */
        const val FADE_IN_RATE = 25.8f
    }
}
