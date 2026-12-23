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
import org.joml.Quaternionfc
import org.joml.Vector3f

/** Glass cubes lit along their edges: one quad a face, with the edge light worked out per pixel. */
class GlowCubes {
    private var points = FloatArray(INITIAL * STRIDE)
    private var colors = IntArray(INITIAL)
    private var size = 0

    private var cameraX = 0.0
    private var cameraY = 0.0
    private var cameraZ = 0.0

    private val axisX = Vector3f()
    private val axisY = Vector3f()
    private val axisZ = Vector3f()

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

    /** A cube [half] blocks from its centre to each face, turned by [rotation]. */
    fun cube(
        x: Double,
        y: Double,
        z: Double,
        half: Float,
        rotation: Quaternionfc,
        argb: Int,
    ) {
        val cx = (x - cameraX).toFloat()
        val cy = (y - cameraY).toFloat()
        val cz = (z - cameraZ).toFloat()
        rotation.transform(axisX.set(half, 0f, 0f))
        rotation.transform(axisY.set(0f, half, 0f))
        rotation.transform(axisZ.set(0f, 0f, half))
        face(cx, cy, cz, axisX, axisY, axisZ, 1f, argb)
        face(cx, cy, cz, axisX, axisY, axisZ, -1f, argb)
        face(cx, cy, cz, axisY, axisZ, axisX, 1f, argb)
        face(cx, cy, cz, axisY, axisZ, axisX, -1f, argb)
        face(cx, cy, cz, axisZ, axisX, axisY, 1f, argb)
        face(cx, cy, cz, axisZ, axisX, axisY, -1f, argb)
    }

    private fun face(
        cx: Float,
        cy: Float,
        cz: Float,
        normal: Vector3f,
        u: Vector3f,
        v: Vector3f,
        side: Float,
        argb: Int,
    ) {
        val fx = cx + normal.x * side
        val fy = cy + normal.y * side
        val fz = cz + normal.z * side
        for (corner in 0 until 4) {
            val su = CORNER_U[corner]
            val sv = CORNER_V[corner]
            vertex(fx + u.x * su + v.x * sv, fy + u.y * su + v.y * sv, fz + u.z * su + v.z * sv, su, sv, argb)
        }
    }

    private fun vertex(
        x: Float,
        y: Float,
        z: Float,
        u: Float,
        v: Float,
        argb: Int,
    ) {
        if (size == colors.size) {
            points = points.copyOf(points.size * 2)
            colors = colors.copyOf(colors.size * 2)
        }
        val at = size * STRIDE
        points[at] = x
        points[at + 1] = y
        points[at + 2] = z
        points[at + 3] = u
        points[at + 4] = v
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
            for (i in 0 until size) {
                val at = i * STRIDE
                buffer.addVertex(pose, points[at], points[at + 1], points[at + 2]).setUv(points[at + 3], points[at + 4]).setColor(colors[i])
            }
        }
    }

    companion object {
        private const val INITIAL = 512
        private const val STRIDE = 5

        private val CORNER_U = floatArrayOf(-1f, 1f, 1f, -1f)
        private val CORNER_V = floatArrayOf(-1f, -1f, 1f, 1f)

        private val SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/glow_panel")

        private fun pipeline(
            name: String,
            blend: BlendFunction,
        ): RenderPipeline = PostPipelines.track(
            RenderPipeline
                .builder(RenderPipelines.MATRICES_FOG_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/$name"))
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withShaderDefine("CUBE")
                .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withColorTargetState(ColorTargetState(blend))
                .withDepthStencilState(DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
                .withCull(false)
                .build(),
        )

        private val ADDITIVE_PIPELINE = pipeline("glow_cube_additive", BlendFunction.LIGHTNING)
        private val TRANSLUCENT_PIPELINE = pipeline("glow_cube_translucent", BlendFunction.TRANSLUCENT)

        private val ADDITIVE: RenderType =
            RenderType.create(
                "delicate_glow_cube_additive",
                RenderSetup.nonOitBuilder(ADDITIVE_PIPELINE).createRenderSetup(),
            )

        private val TRANSLUCENT: RenderType =
            RenderType.create(
                "delicate_glow_cube_translucent",
                RenderSetup.nonOitBuilder(TRANSLUCENT_PIPELINE).sortOnUpload().createRenderSetup(),
            )

        val available: Boolean
            get() = PostPipelines.usable(ADDITIVE_PIPELINE) && PostPipelines.usable(TRANSLUCENT_PIPELINE)
    }
}
