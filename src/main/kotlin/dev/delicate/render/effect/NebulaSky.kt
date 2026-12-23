package dev.delicate.render.effect

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.UniformType
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.Skybox
import dev.delicate.render.gpu.GpuFrame
import dev.delicate.render.gpu.PostPipelines
import dev.delicate.render.gpu.UniformBlock
import dev.delicate.util.SkyboxImages
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.Identifier

object NebulaSky {
    private val SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/nebula_sky")

    private val pipeline: RenderPipeline by lazy {
        PostPipelines.track(
            RenderPipeline
                // The transforms and projection the shader reads.
                .builder(RenderPipelines.MATRICES_FOG_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/nebula_sky"))
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withBindGroupLayout(
                    BindGroupLayout
                        .builder()
                        .withUniform("NebulaStyle", UniformType.UNIFORM_BUFFER)
                        .withUniform("SkyImage", UniformType.COMBINED_IMAGE_SAMPLER)
                        .build(),
                ).withColorTargetState(ColorTargetState(BlendFunction.TRANSLUCENT))
                .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .build(),
        )
    }

    private val styleBlock =
        UniformBlock("Delicate nebula sky") {
            it.putVec4().putVec4().putVec4().putVec4()
        }

    /** Bound while the Nebula is showing, since the sampler cannot be left empty. */
    private var blank: DynamicTexture? = null

    private var picture: DynamicTexture? = null

    val available: Boolean
        get() = PostPipelines.usable(pipeline)

    /** Loads the textures before the sky pass opens, since 26.3 refuses texture uploads inside a render pass. */
    fun prepare(module: Skybox) {
        if (blank == null) blank = DynamicTexture({ "delicate skybox blank" }, NativeImage(1, 1, false).also { it.setPixel(0, 0, -1) })
        picture = if (module.imageActive()) SkyboxImages.texture(module.nebulaImage.current) else null
    }

    fun render(
        cube: GpuBuffer,
        pass: RenderPass,
    ): Boolean {
        val module = ModuleManager.get<Skybox>() ?: return false
        if (!available) return false

        val blank = blank ?: return false
        val picture = picture
        val mode =
            when {
                picture == null -> 0f
                SkyboxImages.panorama -> 2f
                else -> 1f
            }
        val preset = module.nebulaPreset()
        val texture = picture ?: blank

        val style =
            styleBlock.write {
                it
                    .putVec4(GpuFrame.seconds(), module.nebulaScale.value, module.nebulaBrightness.value, mode)
                    .putVec4(preset.r, preset.g, preset.b, preset.stars)
                    .putVec4(preset.backgroundR, preset.backgroundG, preset.backgroundB, module.nebulaSpeed.value)
                    .putVec4(module.nebulaAnimation.value.toFloat(), preset.pattern.toFloat(), 0f, 0f)
            }

        return SkyCube.draw(pipeline, cube, pass, "NebulaStyle", style) { it.setUniform("SkyImage", texture.textureView, texture.sampler) }
    }
}
