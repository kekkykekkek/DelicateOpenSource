package dev.delicate.render

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.CompareOp
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import dev.delicate.mixin.accessor.DrawContextAccessor
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.GuiPipeline
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.pipeline.RenderPipelines
import net.minecraft.client.renderer.state.gui.GuiElementRenderState
import net.minecraft.client.renderer.state.gui.GuiRenderState
import net.minecraft.resources.Identifier
import org.joml.Matrix3x2fc
import kotlin.math.ceil
import kotlin.math.floor

/** GPU-rasterised corner arcs. */
object RoundedCorners {
    private val SHADER = Identifier.fromNamespaceAndPath("delicate", "core/rounded_rect")

    /** Mirrors vanilla's GUI pipeline, which on 26.4 draws into a colour-only pass with no depth state. */
    private val pipeline: GuiPipeline? =
        runCatching {
            val built =
                RenderPipeline
                    .builder(RenderPipelines.GLOBALS_SNIPPET)
                    .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                    .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                    .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/rounded_rect"))
                    .withVertexShader(SHADER)
                    .withFragmentShader(SHADER)
                    .withColorTargetState(ColorTargetState(BlendFunction.TRANSLUCENT))
                    .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR_NORMAL)
                    .withPrimitiveTopology(PrimitiveTopology.QUADS)
                    .withCull(false)
                    .build()
            GuiPipeline.of { built }
        }.getOrNull()

    val available: Boolean get() = pipeline != null

    // Batching: vanilla places each GUI element by searching every element before it, so a
    // shape's quads go out as one element instead of seven.
    private var depth = 0
    private var batchState: GuiRenderState? = null
    private var batchScissor: ScreenRectangle? = null
    private var count = 0
    private var positions = FloatArray(QUAD_FLOATS * 16)
    private var colors = IntArray(4 * 16)
    private var inners = FloatArray(16)
    private var softs = FloatArray(16)
    private var strokes = FloatArray(16)
    private var minX = 0f
    private var minY = 0f
    private var maxX = 0f
    private var maxY = 0f

    /** Opens a batch: quads queued until the matching [end] become one element. Nests. */
    fun begin() {
        depth++
    }

    fun end() {
        if (depth == 0) return
        depth--
        if (depth == 0) flush()
    }

    /** Queues one quad; u/v are arc-space coords (0 = solid), innerRatio > 0 makes a ring. */
    @Suppress("LongParameterList")
    fun quad(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        u1: Float,
        v1: Float,
        u2: Float,
        v2: Float,
        colorTopLeft: Int,
        colorTopRight: Int,
        colorBottomRight: Int,
        colorBottomLeft: Int,
        innerRatio: Float,
        scissor: ScreenRectangle?,
    ) = quad(
        context,
        x1.toFloat(),
        y1.toFloat(),
        x2.toFloat(),
        y2.toFloat(),
        u1,
        v1,
        u2,
        v2,
        colorTopLeft,
        colorTopRight,
        colorBottomRight,
        colorBottomLeft,
        innerRatio,
        0f,
        0f,
        scissor,
    )

    /** Queues one quad at fractional coordinates. u/v are arc-space coords (0 = solid). */
    @Suppress("LongParameterList")
    fun quad(
        context: GuiGraphicsExtractor,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        u1: Float,
        v1: Float,
        u2: Float,
        v2: Float,
        colorTopLeft: Int,
        colorTopRight: Int,
        colorBottomRight: Int,
        colorBottomLeft: Int,
        innerRatio: Float,
        softness: Float,
        strokePx: Float,
        scissor: ScreenRectangle?,
    ) {
        val target = pipeline ?: return
        // The GPU rejects a 0x0 scissor, which crashes the frame.
        if (scissor != null && (scissor.width() <= 0 || scissor.height() <= 0)) return
        val state =
            @Suppress("CAST_NEVER_SUCCEEDS")
            (context as DrawContextAccessor).getGuiRenderState()

        // A batch holds one clip; a quad under another one starts the next element.
        if (count > 0 && (state !== batchState || scissor != batchScissor)) flush()
        batchState = state
        batchScissor = scissor

        val pose = context.pose()
        ensureRoom()
        val p = count * QUAD_FLOATS
        val c = count * 4
        vertex(pose, p, x1, y1, u1, v1)
        vertex(pose, p + 4, x1, y2, u1, v2)
        vertex(pose, p + 8, x2, y2, u2, v2)
        vertex(pose, p + 12, x2, y1, u2, v1)
        colors[c] = colorTopLeft
        colors[c + 1] = colorBottomLeft
        colors[c + 2] = colorBottomRight
        colors[c + 3] = colorTopRight
        inners[count] = innerRatio
        softs[count] = softness
        strokes[count] = strokePx / STROKE_SCALE
        count++

        if (depth == 0) flush()
    }

    private fun vertex(
        pose: Matrix3x2fc,
        at: Int,
        x: Float,
        y: Float,
        u: Float,
        v: Float,
    ) {
        val tx = pose.m00() * x + pose.m10() * y + pose.m20()
        val ty = pose.m01() * x + pose.m11() * y + pose.m21()
        positions[at] = tx
        positions[at + 1] = ty
        positions[at + 2] = u
        positions[at + 3] = v
        if (count == 0 && at % QUAD_FLOATS == 0) {
            minX = tx
            maxX = tx
            minY = ty
            maxY = ty
        } else {
            if (tx < minX) minX = tx
            if (tx > maxX) maxX = tx
            if (ty < minY) minY = ty
            if (ty > maxY) maxY = ty
        }
    }

    private fun ensureRoom() {
        if (count < inners.size) return
        val size = inners.size * 2
        positions = positions.copyOf(size * QUAD_FLOATS)
        colors = colors.copyOf(size * 4)
        inners = inners.copyOf(size)
        softs = softs.copyOf(size)
        strokes = strokes.copyOf(size)
    }

    private fun flush() {
        val state = batchState
        val target = pipeline
        if (count == 0 || state == null || target == null) {
            count = 0
            return
        }
        val bx = floor(minX).toInt()
        val by = floor(minY).toInt()
        val rect = ScreenRectangle(bx, by, ceil(maxX).toInt() - bx, ceil(maxY).toInt() - by)
        val scissor = batchScissor
        state.addGuiElement(
            BatchElement(
                target,
                positions.copyOf(count * QUAD_FLOATS),
                colors.copyOf(count * 4),
                inners.copyOf(count),
                softs.copyOf(count),
                strokes.copyOf(count),
                scissor,
                scissor?.intersection(rect) ?: rect,
            ),
        )
        count = 0
    }

    /** A shape's quads as one GUI element; [positions] holds x, y, u, v per vertex, already posed. */
    private class BatchElement(
        private val pipeline: GuiPipeline,
        private val positions: FloatArray,
        private val colors: IntArray,
        private val inners: FloatArray,
        private val softs: FloatArray,
        private val strokes: FloatArray,
        private val scissor: ScreenRectangle?,
        private val bounds: ScreenRectangle,
    ) : GuiElementRenderState {
        override fun buildVertices(consumer: VertexConsumer) {
            for (q in inners.indices) {
                val inner = inners[q]
                for (k in 0 until 4) {
                    val at = q * QUAD_FLOATS + k * 4
                    consumer
                        .addVertex(positions[at], positions[at + 1], 0f)
                        .setUv(positions[at + 2], positions[at + 3])
                        .setColor(colors[q * 4 + k])
                        // NORMAL is the only spare vertex channel: ring ratio, edge softness, stroke width.
                        .setNormal(inner, softs[q], strokes[q])
                }
            }
        }

        override fun pipeline(): GuiPipeline = pipeline

        override fun textureSetup(): TextureSetup = TextureSetup.noTexture()

        override fun scissorArea(): ScreenRectangle? = scissor

        override fun bounds(): ScreenRectangle = bounds
    }

    /** Four vertices of x, y, u, v. */
    private const val QUAD_FLOATS = 16

    /** Stroke widths travel as a signed byte fraction, so they are sent divided by this; the shader multiplies back. */
    private const val STROKE_SCALE = 16f
}
