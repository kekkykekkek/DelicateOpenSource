package dev.delicate.render.effect

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import dev.delicate.render.CameraState
import dev.delicate.render.gpu.PostPipelines
import net.minecraft.client.renderer.DynamicGpuData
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
        val compiled = PostPipelines.compiled(pipeline, pass.activeSubpass()) ?: return false
        val indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS)
        // The sky's model view is the camera's rotation alone, which CameraState holds for this frame.
        val transforms = RenderSystem.getDynamicUniforms().writeTransforms(DynamicGpuData.Transform(CameraState.viewMatrix, WHITE, NO_OFFSET, IDENTITY))[0]

        pass.setPipeline(compiled)
        RenderSystem.bindDefaultUniforms(pass)
        pass.setUniform("DynamicTransforms", transforms)
        pass.setUniform(styleName, style)
        bind(pass)
        pass.setVertexBuffer(0, cube.slice())
        pass.setIndexBuffer(indices.getBuffer(INDICES), indices.type())
        pass.drawIndexed(INDICES, 1, 0, 0, 0)
        return true
    }
}
