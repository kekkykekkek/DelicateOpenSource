package dev.delicate.render.effect

import com.mojang.blaze3d.buffers.GpuBuffer
import com.mojang.blaze3d.pipeline.BlendFunction
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.shaders.UniformType
import com.mojang.blaze3d.systems.RenderPass
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexFormat
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.Skybox
import dev.delicate.render.gpu.GpuFrame
import dev.delicate.render.gpu.PostPipelines
import dev.delicate.render.gpu.UniformBlock
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier

/** The Skybox module's Synthwave sky, drawn over vanilla's End sky cube in place of its texture. */
object SynthwaveSky {
    private val SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/synthwave_sky")

    private val pipeline: RenderPipeline by lazy {
        PostPipelines.track(
            RenderPipeline
                // The transforms and projection the shader reads.
                .builder(RenderPipelines.MATRICES_FOG_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/synthwave_sky"))
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withUniform("SynthwaveStyle", UniformType.UNIFORM_BUFFER)
                .withBlend(BlendFunction.TRANSLUCENT)
                .withVertexFormat(DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS)
                .build(),
        )
    }

    private val styleBlock =
        UniformBlock("Delicate synthwave style") {
            it.putVec4().putVec4()
        }

    /** False until the shader has compiled, and if it ever fails to; vanilla's End sky is drawn then. */
    val available: Boolean
        get() = PostPipelines.usable(pipeline)

    /** Draws the sky over [cube], the End sky's six faces. Returns false if it could not. */
    fun render(
        cube: GpuBuffer,
        pass: RenderPass,
    ): Boolean {
        val module = ModuleManager.get<Skybox>() ?: return false
        if (!available) return false

        val style =
            styleBlock.write {
                it
                    .putVec4(GpuFrame.seconds(), module.synthwaveSun.value, module.skyBrightness.value, module.synthwaveGlow.value)
                    .putVec4(module.skySpeed.value, 0f, 0f, 0f)
            }

        return SkyCube.draw(pipeline, cube, pass, "SynthwaveStyle", style)
    }
}
