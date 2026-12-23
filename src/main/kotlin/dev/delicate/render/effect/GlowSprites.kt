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

/** Camera-facing soft points of light hung in the world: motes, sparks, embers. */
class GlowSprites {
    private var xs = FloatArray(INITIAL)
    private var ys = FloatArray(INITIAL)
    private var zs = FloatArray(INITIAL)
    private var sizes = FloatArray(INITIAL)
    private var colors = IntArray(INITIAL)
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
    }

    /** A sprite [radius] blocks across its glow, centred on the point. */
    fun add(
        x: Double,
        y: Double,
        z: Double,
        radius: Float,
        argb: Int,
    ) {
        if (size == xs.size) grow()
        xs[size] = (x - cameraX).toFloat()
        ys[size] = (y - cameraY).toFloat()
        zs[size] = (z - cameraZ).toFloat()
        sizes[size] = radius
        colors[size] = argb
        size++
    }

    fun submit(
        collector: SubmitNodeCollector,
        poseStack: PoseStack,
        additive: Boolean,
    ) {
        if (size == 0) return
        collector.order(0).submitCustomGeometry(poseStack, if (additive) ADDITIVE else TRANSLUCENT) { pose, buffer ->
            for (i in 0 until size) emit(pose, buffer, i)
        }
    }

    private fun emit(
        pose: PoseStack.Pose,
        buffer: VertexConsumer,
        i: Int,
    ) {
        val x = xs[i]
        val y = ys[i]
        val z = zs[i]
        val distance = sqrt(x * x + y * y + z * z)
        if (distance < 1.0e-4f) return

        // The camera sits at the origin of these coordinates: face it, keeping the sprite's up as near world up as it goes.
        val fx = x / distance
        val fy = y / distance
        val fz = z / distance
        var rx = -fz
        var rz = fx
        val flat = sqrt(rx * rx + rz * rz)
        if (flat < 1.0e-4f) {
            rx = 1f
            rz = 0f
        } else {
            rx /= flat
            rz /= flat
        }
        val ux = -rz * fy
        val uy = rz * fx - rx * fz
        val uz = rx * fy

        val s = sizes[i]
        val color = colors[i]
        buffer.addVertex(pose, x - (rx + ux) * s, y - uy * s, z - (rz + uz) * s).setUv(-1f, -1f).setColor(color)
        buffer.addVertex(pose, x + (rx - ux) * s, y - uy * s, z + (rz - uz) * s).setUv(1f, -1f).setColor(color)
        buffer.addVertex(pose, x + (rx + ux) * s, y + uy * s, z + (rz + uz) * s).setUv(1f, 1f).setColor(color)
        buffer.addVertex(pose, x - (rx - ux) * s, y + uy * s, z - (rz - uz) * s).setUv(-1f, 1f).setColor(color)
    }

    private fun grow() {
        val capacity = xs.size * 2
        xs = xs.copyOf(capacity)
        ys = ys.copyOf(capacity)
        zs = zs.copyOf(capacity)
        sizes = sizes.copyOf(capacity)
        colors = colors.copyOf(capacity)
    }

    companion object {
        private const val INITIAL = 128

        private val SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/glow_sprite")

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

        private val ADDITIVE_PIPELINE = pipeline("glow_sprite_additive", BlendFunction.LIGHTNING)
        private val TRANSLUCENT_PIPELINE = pipeline("glow_sprite_translucent", BlendFunction.TRANSLUCENT)

        val ADDITIVE: RenderType =
            RenderType.create(
                "delicate_glow_sprite_additive",
                RenderSetup.nonOitBuilder(ADDITIVE_PIPELINE).createRenderSetup(),
            )

        val TRANSLUCENT: RenderType =
            RenderType.create(
                "delicate_glow_sprite_translucent",
                RenderSetup.nonOitBuilder(TRANSLUCENT_PIPELINE).sortOnUpload().createRenderSetup(),
            )

        val available: Boolean
            get() = PostPipelines.usable(ADDITIVE_PIPELINE) && PostPipelines.usable(TRANSLUCENT_PIPELINE)
    }
}
