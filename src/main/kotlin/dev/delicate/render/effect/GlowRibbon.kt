package dev.delicate.render.effect

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.CompareOp
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import dev.delicate.render.gpu.PostPipelines
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.pipeline.RenderPipelines
import net.minecraft.client.renderer.rendertype.RenderSetup
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.resources.Identifier
import kotlin.math.sqrt

/** Camera-facing strips of soft light through world space: trails, lightning, beams. */
class GlowRibbon {
    private var xs = FloatArray(INITIAL)
    private var ys = FloatArray(INITIAL)
    private var zs = FloatArray(INITIAL)
    private var widths = FloatArray(INITIAL)
    private var colors = IntArray(INITIAL)

    private var starts = IntArray(16)
    private var cores = FloatArray(16)
    private var stripCount = 0
    private var size = 0

    private var cameraX = 0.0
    private var cameraY = 0.0
    private var cameraZ = 0.0

    val isEmpty: Boolean get() = size == 0

    fun reset(
        cameraX: Double,
        cameraY: Double,
        cameraZ: Double,
    ) {
        this.cameraX = cameraX
        this.cameraY = cameraY
        this.cameraZ = cameraZ
        size = 0
        stripCount = 0
    }

    /** Starts a strip; [core] is how white-hot its centre line is, 0..1. */
    fun begin(core: Float) {
        if (stripCount == starts.size) {
            starts = starts.copyOf(stripCount * 2)
            cores = cores.copyOf(stripCount * 2)
        }
        starts[stripCount] = size
        cores[stripCount] = core.coerceIn(0f, 1f)
        stripCount++
    }

    fun point(
        x: Double,
        y: Double,
        z: Double,
        width: Float,
        argb: Int,
    ) {
        if (size == xs.size) grow()
        xs[size] = (x - cameraX).toFloat()
        ys[size] = (y - cameraY).toFloat()
        zs[size] = (z - cameraZ).toFloat()
        widths[size] = width
        colors[size] = argb
        size++
    }

    fun submit(
        collector: SubmitNodeCollector,
        poseStack: PoseStack,
        additive: Boolean,
    ) {
        if (size < 2) return
        collector.order(0).submitCustomGeometry(poseStack, if (additive) ADDITIVE else TRANSLUCENT) { pose, buffer ->
            for (strip in 0 until stripCount) {
                val to = if (strip + 1 < stripCount) starts[strip + 1] else size
                emitStrip(pose, buffer, starts[strip], to, cores[strip])
            }
        }
    }

    private fun emitStrip(
        pose: PoseStack.Pose,
        buffer: VertexConsumer,
        from: Int,
        to: Int,
        core: Float,
    ) {
        if (to - from < 2) return

        var sideX = 0f
        var sideY = 1f
        var sideZ = 0f

        var lastLeftX = 0f
        var lastLeftY = 0f
        var lastLeftZ = 0f
        var lastRightX = 0f
        var lastRightY = 0f
        var lastRightZ = 0f

        for (i in from until to) {
            val ahead = if (i + 1 < to) i + 1 else i
            val behind = if (i > from) i - 1 else i

            val tx = xs[ahead] - xs[behind]
            val ty = ys[ahead] - ys[behind]
            val tz = zs[ahead] - zs[behind]

            // The camera is at the origin of these coordinates, so -point looks back at it.
            val cx = ty * -zs[i] - tz * -ys[i]
            val cy = tz * -xs[i] - tx * -zs[i]
            val cz = tx * -ys[i] - ty * -xs[i]
            val length = sqrt(cx * cx + cy * cy + cz * cz)

            // Heading straight at the camera leaves no side to face; keep the last one.
            if (length > 1.0e-6f) {
                sideX = cx / length
                sideY = cy / length
                sideZ = cz / length
            }

            val half = widths[i] * 0.5f
            val leftX = xs[i] - sideX * half
            val leftY = ys[i] - sideY * half
            val leftZ = zs[i] - sideZ * half
            val rightX = xs[i] + sideX * half
            val rightY = ys[i] + sideY * half
            val rightZ = zs[i] + sideZ * half

            if (i > from) {
                buffer.addVertex(pose, lastLeftX, lastLeftY, lastLeftZ).setUv(core, 0f).setColor(colors[i - 1])
                buffer.addVertex(pose, lastRightX, lastRightY, lastRightZ).setUv(core, 1f).setColor(colors[i - 1])
                buffer.addVertex(pose, rightX, rightY, rightZ).setUv(core, 1f).setColor(colors[i])
                buffer.addVertex(pose, leftX, leftY, leftZ).setUv(core, 0f).setColor(colors[i])
            }

            lastLeftX = leftX
            lastLeftY = leftY
            lastLeftZ = leftZ
            lastRightX = rightX
            lastRightY = rightY
            lastRightZ = rightZ
        }
    }

    private fun grow() {
        val capacity = xs.size * 2
        xs = xs.copyOf(capacity)
        ys = ys.copyOf(capacity)
        zs = zs.copyOf(capacity)
        widths = widths.copyOf(capacity)
        colors = colors.copyOf(capacity)
    }

    companion object {
        private const val INITIAL = 256

        private val SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/glow_ribbon")

        private fun pipeline(
            name: String,
            blend: BlendFunction,
        ): RenderPipeline = PostPipelines.track(
            RenderPipeline
                .builder(RenderPipelines.MATRICES_FOG_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/$name"))
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withColorTargetState(ColorTargetState(blend))
                .withDepthStencilState(DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
                .withCull(false)
                .build(),
        )

        private val ADDITIVE_PIPELINE = pipeline("glow_ribbon_additive", BlendFunction.LIGHTNING)
        private val TRANSLUCENT_PIPELINE = pipeline("glow_ribbon_translucent", BlendFunction.TRANSLUCENT)

        /** Light adds up where ribbons cross: the glowing look, best on dark backgrounds. */
        val ADDITIVE: RenderType =
            RenderType.create(
                "delicate_glow_ribbon_additive",
                RenderSetup.nonOitBuilder(ADDITIVE_PIPELINE).createRenderSetup(),
            )

        /** Plain alpha blending, which still reads against bright sky and snow. */
        val TRANSLUCENT: RenderType =
            RenderType.create(
                "delicate_glow_ribbon_translucent",
                RenderSetup.nonOitBuilder(TRANSLUCENT_PIPELINE).sortOnUpload().createRenderSetup(),
            )

        val available: Boolean
            get() = PostPipelines.usable(ADDITIVE_PIPELINE) && PostPipelines.usable(TRANSLUCENT_PIPELINE)
    }
}
