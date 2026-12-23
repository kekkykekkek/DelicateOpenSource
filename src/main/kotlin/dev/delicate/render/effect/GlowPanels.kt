package dev.delicate.render.effect

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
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
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Surfaces lit from their edges: neon outlines with a halo and light climbing a wall. */
class GlowPanels {
    private var points = FloatArray(INITIAL * STRIDE)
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

    /** A flat neon outline round the rectangle at height [y], its light spreading [spread] blocks either side and a faint fill inside. */
    fun outline(
        x1: Double,
        z1: Double,
        x2: Double,
        z2: Double,
        y: Double,
        spread: Float,
        argb: Int,
    ) {
        val reach = spread * HALO_REACH
        val half = min(x2 - x1, z2 - z1) / 2.0
        val wide = x2 - x1 >= z2 - z1
        val midX = (x1 + x2) / 2.0
        val midZ = (z1 + z2) / 2.0
        // Where each corner's diagonal meets the middle; every point inside is nearest the edge its quarter faces.
        val nearX = if (wide) x1 + half else midX
        val nearZ = if (wide) midZ else z1 + half
        val farX = if (wide) x2 - half else midX
        val farZ = if (wide) midZ else z2 - half

        val cornerX = doubleArrayOf(x1, x2, x2, x1)
        val cornerZ = doubleArrayOf(z1, z1, z2, z2)
        val innerX = doubleArrayOf(nearX, if (wide) farX else nearX, farX, if (wide) nearX else farX)
        val innerZ = doubleArrayOf(nearZ, if (wide) farZ else nearZ, farZ, if (wide) nearZ else farZ)
        val outX = doubleArrayOf(-1.0, 1.0, 1.0, -1.0)
        val outZ = doubleArrayOf(-1.0, -1.0, 1.0, 1.0)
        val depth = half.toFloat()

        for (a in 0 until 4) {
            val b = (a + 1) % 4
            vertex(cornerX[a], y, cornerZ[a], 0f, spread, argb)
            vertex(cornerX[b], y, cornerZ[b], 0f, spread, argb)
            vertex(innerX[b], y, innerZ[b], depth, spread, argb)
            vertex(innerX[a], y, innerZ[a], depth, spread, argb)

            vertex(cornerX[a], y, cornerZ[a], 0f, spread, argb)
            vertex(cornerX[b], y, cornerZ[b], 0f, spread, argb)
            vertex(cornerX[b] + outX[b] * reach, y, cornerZ[b] + outZ[b] * reach, -reach, spread, argb)
            vertex(cornerX[a] + outX[a] * reach, y, cornerZ[a] + outZ[a] * reach, -reach, spread, argb)
        }
    }

    /** A flat neon circle of [radius] round the point at height [y], its light spreading [spread] blocks either side. */
    fun ring(
        x: Double,
        y: Double,
        z: Double,
        radius: Double,
        spread: Float,
        argb: Int,
    ) {
        val reach = spread * HALO_REACH
        val inner = min(reach.toDouble(), radius)
        val outer = radius + reach
        val segments = (radius * RING_SEGMENTS_PER_BLOCK).toInt().coerceIn(RING_MIN_SEGMENTS, RING_MAX_SEGMENTS)
        val step = Math.PI * 2.0 / segments
        for (i in 0 until segments) {
            val ax = cos(i * step)
            val az = sin(i * step)
            val bx = cos((i + 1) * step)
            val bz = sin((i + 1) * step)
            vertex(x + ax * radius, y, z + az * radius, 0f, spread, argb)
            vertex(x + bx * radius, y, z + bz * radius, 0f, spread, argb)
            vertex(x + bx * (radius - inner), y, z + bz * (radius - inner), inner.toFloat(), spread, argb)
            vertex(x + ax * (radius - inner), y, z + az * (radius - inner), inner.toFloat(), spread, argb)

            vertex(x + ax * radius, y, z + az * radius, 0f, spread, argb)
            vertex(x + bx * radius, y, z + bz * radius, 0f, spread, argb)
            vertex(x + bx * outer, y, z + bz * outer, -reach, spread, argb)
            vertex(x + ax * outer, y, z + az * outer, -reach, spread, argb)
        }
    }

    /** Light rising [rise] blocks up the four sides of the rectangle from [y], gone by the top. */
    fun curtain(
        x1: Double,
        z1: Double,
        x2: Double,
        z2: Double,
        y: Double,
        rise: Double,
        argb: Int,
    ) {
        val top = y + rise
        val spread = -(rise * CURTAIN_FALLOFF).toFloat()
        val height = rise.toFloat()
        val clear = argb and 0xFFFFFF
        val cornerX = doubleArrayOf(x1, x2, x2, x1)
        val cornerZ = doubleArrayOf(z1, z1, z2, z2)
        for (a in 0 until 4) {
            val b = (a + 1) % 4
            vertex(cornerX[a], y, cornerZ[a], 0f, spread, argb)
            vertex(cornerX[b], y, cornerZ[b], 0f, spread, argb)
            vertex(cornerX[b], top, cornerZ[b], height, spread, clear)
            vertex(cornerX[a], top, cornerZ[a], height, spread, clear)
        }
    }

    fun submit(
        collector: SubmitNodeCollector,
        poseStack: PoseStack,
        additive: Boolean,
        depthTested: Boolean,
    ) {
        if (size == 0) return
        val type =
            when {
                additive && depthTested -> ADDITIVE
                additive -> ADDITIVE_THROUGH
                depthTested -> TRANSLUCENT
                else -> TRANSLUCENT_THROUGH
            }
        collector.order(0).submitCustomGeometry(poseStack, type) { pose, buffer ->
            for (i in 0 until size) {
                val at = i * STRIDE
                buffer.addVertex(pose, points[at], points[at + 1], points[at + 2]).setUv(points[at + 3], points[at + 4]).setColor(colors[i])
            }
        }
    }

    private fun vertex(
        x: Double,
        y: Double,
        z: Double,
        distance: Float,
        spread: Float,
        argb: Int,
    ) {
        if (size == colors.size) {
            points = points.copyOf(points.size * 2)
            colors = colors.copyOf(colors.size * 2)
        }
        val at = size * STRIDE
        points[at] = (x - cameraX).toFloat()
        points[at + 1] = (y - cameraY).toFloat()
        points[at + 2] = (z - cameraZ).toFloat()
        points[at + 3] = distance
        points[at + 4] = spread
        colors[size] = argb
        size++
    }

    companion object {
        private const val INITIAL = 512
        private const val STRIDE = 5

        /** The halo is drawn out to this many spreads, where it has faded below 2%. */
        private const val HALO_REACH = 4f

        /** A curtain's light falls off over this fraction of its height. */
        private const val CURTAIN_FALLOFF = 0.45

        private const val RING_SEGMENTS_PER_BLOCK = 16
        private const val RING_MIN_SEGMENTS = 24
        private const val RING_MAX_SEGMENTS = 128

        private val SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/glow_panel")

        private fun pipeline(
            name: String,
            blend: BlendFunction,
            depth: CompareOp,
        ): RenderPipeline = PostPipelines.track(
            RenderPipeline
                .builder(RenderPipelines.MATRICES_FOG_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/$name"))
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withColorTargetState(ColorTargetState(blend))
                .withDepthStencilState(DepthStencilState(depth, false))
                .withCull(false)
                .build(),
        )

        private val PIPELINES =
            listOf(
                pipeline("glow_panel_additive", BlendFunction.LIGHTNING, CompareOp.GREATER_THAN_OR_EQUAL),
                pipeline("glow_panel_additive_through", BlendFunction.LIGHTNING, CompareOp.ALWAYS_PASS),
                pipeline("glow_panel_translucent", BlendFunction.TRANSLUCENT, CompareOp.GREATER_THAN_OR_EQUAL),
                pipeline("glow_panel_translucent_through", BlendFunction.TRANSLUCENT, CompareOp.ALWAYS_PASS),
            )

        private fun type(
            name: String,
            pipeline: RenderPipeline,
            sorted: Boolean,
        ): RenderType {
            val setup = RenderSetup.nonOitBuilder(pipeline)
            return RenderType.create(name, (if (sorted) setup.sortOnUpload() else setup).createRenderSetup())
        }

        private val ADDITIVE = type("delicate_glow_panel_additive", PIPELINES[0], false)
        private val ADDITIVE_THROUGH = type("delicate_glow_panel_additive_through", PIPELINES[1], false)
        private val TRANSLUCENT = type("delicate_glow_panel_translucent", PIPELINES[2], true)
        private val TRANSLUCENT_THROUGH = type("delicate_glow_panel_translucent_through", PIPELINES[3], true)

        val available: Boolean
            get() = PIPELINES.all { PostPipelines.usable(it) }
    }
}
