package dev.delicate.render.effect

import com.mojang.blaze3d.buffers.GpuBuffer
import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderPass
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexFormat
import dev.delicate.render.gpu.PostPipelines
import net.minecraft.client.renderer.DynamicUniforms
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f

/** Draws the End sky's six faces with one of the custom sky shaders, into vanilla's open sky pass. */
internal object SkyCube {
    private const val INDICES = 36

    private val WHITE = Vector4f(1f, 1f, 1f, 1f)
    private val NO_OFFSET = Vector3f()
    private val IDENTITY = Matrix4f()

    /** False until [pipeline] has compiled, so vanilla's End sky is drawn instead. */
    fun draw(
        pipeline: RenderPipeline,
        cube: GpuBuffer,
        pass: RenderPass,
        styleName: String,
        style: GpuBufferSlice,
        bind: (RenderPass) -> Unit = {},
    ): Boolean {
        PostPipelines.compiled(pipeline) ?: return false
        val indices = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS)
        // Exactly what vanilla's renderEndSky writes for the same cube, so the faces sit where the End sky's would.
        val transforms =
            RenderSystem.getDynamicUniforms().writeTransforms(DynamicUniforms.Transform(RenderSystem.getModelViewMatrix(), WHITE, NO_OFFSET, IDENTITY))[0]

        pass.setPipeline(pipeline)
        RenderSystem.bindDefaultUniforms(pass)
        pass.setUniform("DynamicTransforms", transforms)
        pass.setUniform(styleName, style)
        bind(pass)
        pass.setVertexBuffer(0, cube)
        pass.setIndexBuffer(indices.getBuffer(INDICES), indices.type())
        pass.drawIndexed(0, 0, INDICES, 1)
        return true
    }
}
