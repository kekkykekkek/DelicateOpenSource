package dev.delicate.render.gpu

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.DepthTestFunction
import net.minecraft.client.Minecraft

/**
 * 1.21.11 stand-in for 26.x's DepthStencilState: a depth test and whether depth is written.
 * 1.21.11 uses ordinary (not reverse) Z, so the far plane clears to 1.0.
 */
data class DepthState(
    val function: DepthTestFunction,
    val write: Boolean,
) {
    companion object {
        /** Always passes and never writes, so the geometry lands on top of the world. */
        val NO_DEPTH = DepthState(DepthTestFunction.NO_DEPTH_TEST, false)

        fun of(pipeline: RenderPipeline): DepthState = DepthState(pipeline.depthTestFunction, pipeline.isWriteDepth)
    }
}

/** The far-plane depth value 1.21.11 clears to. */
const val FAR_DEPTH = 1.0

fun RenderPipeline.Builder.withDepth(depth: DepthState): RenderPipeline.Builder = withDepthTestFunction(depth.function).withDepthWrite(depth.write)

/**
 * Copies [source]'s vertex format, blending, culling, polygon mode, colour writes, depth bias, uniforms, samplers and
 * shader defines onto this builder; location, shaders and depth are left to the caller.
 */
fun RenderPipeline.Builder.copyFrom(source: RenderPipeline): RenderPipeline.Builder {
    withVertexFormat(source.vertexFormat, source.vertexFormatMode)
    source.blendFunction.ifPresentOrElse({ withBlend(it) }, { withoutBlend() })
    withCull(source.isCull)
    withPolygonMode(source.polygonMode)
    withColorWrite(source.isWriteColor, source.isWriteAlpha)
    withColorLogic(source.colorLogic)
    if (source.depthBiasScaleFactor != 0f || source.depthBiasConstant != 0f) withDepthBias(source.depthBiasScaleFactor, source.depthBiasConstant)
    for (uniform in source.uniforms) {
        val format = uniform.textureFormat()
        if (format != null) withUniform(uniform.name(), uniform.type(), format) else withUniform(uniform.name(), uniform.type())
    }
    for (sampler in source.samplers) withSampler(sampler)
    val defines = source.shaderDefines
    for (flag in defines.flags()) withShaderDefine(flag)
    for ((key, value) in defines.values()) {
        value.toIntOrNull()?.let { withShaderDefine(key, it) } ?: value.toFloatOrNull()?.let { withShaderDefine(key, it) }
    }
    return this
}

/** The main render target (on the game renderer in 26.x, on Minecraft in 1.21.11). */
fun mainTarget(): RenderTarget = Minecraft.getInstance().mainRenderTarget
