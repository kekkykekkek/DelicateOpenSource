package dev.delicate.render

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.CompareOp
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import dev.delicate.render.gpu.EspPipelines
import dev.delicate.render.gpu.PostPipelines
import net.minecraft.client.renderer.rendertype.LayeringTransform
import net.minecraft.client.renderer.rendertype.RenderSetup
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.resources.Identifier

/** See-through variants of the vanilla pipelines. */
object ESPRenderLayer {
    /** Always passes and never writes, so the geometry lands on top of the world. */
    private val NO_DEPTH = DepthStencilState(CompareOp.ALWAYS_PASS, false)

    /**
     * [src] with its depth state swapped for [NO_DEPTH]. The full constructor is protected, so the copy is a subclass.
     */
    private class NoDepthPipeline(
        location: Identifier,
        src: RenderPipeline,
    ) : RenderPipeline(
        location,
        src.shaders,
        src.shaderDefines,
        src.bindGroupLayouts,
        src.colorTargetStates.toTypedArray(),
        NO_DEPTH,
        src.polygonMode,
        src.isCull,
        src.vertexFormatBindings.toTypedArray(),
        src.primitiveTopology,
        src.pushConstantSize(),
    )

    /** Copy [src] with depth testing disabled. Pipelines compile on first use, so nothing registers it. */
    private fun noDepth(
        src: RenderPipeline,
        name: String,
    ): RenderPipeline = NoDepthPipeline(Identifier.fromNamespaceAndPath("delicate", name), src)

    /** A render type drawn only by [pipeline], with no improved-transparency (OIT) form. */
    private fun setup(pipeline: RenderPipeline): RenderSetup = RenderSetup
        .nonOitBuilder(pipeline)
        .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
        .createRenderSetup()

    private val PLAIN_LINES_PIPELINE: RenderPipeline by lazy {
        noDepth(EspPipelines.VANILLA_LINES, "rendertype_lines_no_depth")
    }

    /** Anti-aliased see-through lines, or vanilla's should our shader ever fail to compile. */
    val LINES_PIPELINE: RenderPipeline
        get() = if (PostPipelines.usable(EspPipelines.LINES_NO_DEPTH)) EspPipelines.LINES_NO_DEPTH else PLAIN_LINES_PIPELINE

    private val SMOOTH_LINES_NO_DEPTH: RenderType by lazy { RenderType.create("delicate_smooth_lines_no_depth", setup(EspPipelines.LINES_NO_DEPTH)) }
    private val PLAIN_LINES_NO_DEPTH: RenderType by lazy { RenderType.create("delicate_lines_no_depth", setup(PLAIN_LINES_PIPELINE)) }

    val LINES_NO_DEPTH: RenderType
        get() = if (PostPipelines.usable(EspPipelines.LINES_NO_DEPTH)) SMOOTH_LINES_NO_DEPTH else PLAIN_LINES_NO_DEPTH

    private val QUADS_PIPELINE: RenderPipeline by lazy {
        noDepth(EspPipelines.VANILLA_QUADS, "rendertype_quads_no_depth")
    }

    val QUADS_NO_DEPTH: RenderType by lazy {
        RenderType.create("delicate_quads_no_depth", setup(QUADS_PIPELINE))
    }

    private val SMOOTH_LINES_DEPTH: RenderType by lazy { RenderType.create("delicate_smooth_lines_depth", setup(EspPipelines.LINES_DEPTH)) }
    private val PLAIN_LINES_DEPTH: RenderType by lazy { RenderType.create("delicate_lines_depth", setup(EspPipelines.VANILLA_LINES)) }

    val LINES_DEPTH: RenderType
        get() = if (PostPipelines.usable(EspPipelines.LINES_DEPTH)) SMOOTH_LINES_DEPTH else PLAIN_LINES_DEPTH

    val QUADS_DEPTH: RenderType by lazy {
        RenderType.create("delicate_quads_depth", setup(EspPipelines.VANILLA_QUADS))
    }
}
