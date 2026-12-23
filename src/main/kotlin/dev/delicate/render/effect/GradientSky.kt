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
import dev.delicate.module.setting.ModColor
import dev.delicate.render.gpu.GpuFrame
import dev.delicate.render.gpu.PostPipelines
import dev.delicate.render.gpu.UniformBlock
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier

/** The Skybox module's Gradient sky, drawn over vanilla's End sky cube in place of its texture. */
object GradientSky {
    private val SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/gradient_sky")

    private val pipeline: RenderPipeline by lazy {
        PostPipelines.track(
            RenderPipeline
                // The transforms and projection the shader reads.
                .builder(RenderPipelines.MATRICES_FOG_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/gradient_sky"))
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withUniform("GradientStyle", UniformType.UNIFORM_BUFFER)
                .withBlend(BlendFunction.TRANSLUCENT)
                .withVertexFormat(DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS)
                .build(),
        )
    }

    private val styleBlock =
        UniformBlock("Delicate gradient sky") {
            it.putVec4().putVec4().putVec4().putVec4().putVec4()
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

        val top = module.gradientTop.value
        val horizon = module.gradientHorizon.value
        val bottom = module.gradientBottom.value

        val style =
            styleBlock.write {
                it
                    .putVec4(r(top), g(top), b(top), 1f)
                    .putVec4(r(horizon), g(horizon), b(horizon), 1f)
                    .putVec4(r(bottom), g(bottom), b(bottom), 1f)
                    .putVec4(GpuFrame.seconds(), module.gradientStars.value, module.gradientAurora.value, module.skyBrightness.value)
                    .putVec4(module.skySpeed.value, 0f, 0f, 0f)
            }

        return SkyCube.draw(pipeline, cube, pass, "GradientStyle", style)
    }

    private fun r(color: ModColor): Float = color.r / 255f

    private fun g(color: ModColor): Float = color.g / 255f

    private fun b(color: ModColor): Float = color.b / 255f
}
