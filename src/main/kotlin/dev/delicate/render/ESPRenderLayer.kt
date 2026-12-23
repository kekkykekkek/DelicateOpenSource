package dev.delicate.render

import com.mojang.blaze3d.pipeline.RenderPipeline
import dev.delicate.render.gpu.DepthState
import dev.delicate.render.gpu.EspPipelines
import dev.delicate.render.gpu.PostPipelines
import dev.delicate.render.gpu.copyFrom
import dev.delicate.render.gpu.withDepth
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.rendertype.LayeringTransform
import net.minecraft.client.renderer.rendertype.RenderSetup
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.resources.Identifier

/** See-through variants of the vanilla pipelines. */
object ESPRenderLayer {
    /** Copy [src] with depth testing disabled. */
    private fun noDepth(
        src: RenderPipeline,
        name: String,
    ): RenderPipeline = RenderPipelines.register(
        RenderPipeline
            .builder()
            .withLocation(Identifier.fromNamespaceAndPath("delicate", name))
            .withVertexShader(src.vertexShader)
            .withFragmentShader(src.fragmentShader)
            .copyFrom(src)
            .withDepth(DepthState.NO_DEPTH)
            .build(),
    )

    private fun setup(pipeline: RenderPipeline): RenderSetup = RenderSetup
        .builder(pipeline)
        .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
        .createRenderSetup()

    private val PLAIN_LINES_PIPELINE: RenderPipeline by lazy {
        noDepth(RenderPipelines.LINES_TRANSLUCENT, "rendertype_lines_no_depth")
    }

    /** Anti-aliased see-through lines, or vanilla's should our shader ever fail to compile. */
    val LINES_PIPELINE: RenderPipeline
        get() = if (PostPipelines.usable(EspPipelines.LINES_NO_DEPTH)) EspPipelines.LINES_NO_DEPTH else PLAIN_LINES_PIPELINE

    private val SMOOTH_LINES_NO_DEPTH: RenderType by lazy { RenderType.create("delicate_smooth_lines_no_depth", setup(EspPipelines.LINES_NO_DEPTH)) }
    private val PLAIN_LINES_NO_DEPTH: RenderType by lazy { RenderType.create("delicate_lines_no_depth", setup(PLAIN_LINES_PIPELINE)) }

    val LINES_NO_DEPTH: RenderType
        get() = if (PostPipelines.usable(EspPipelines.LINES_NO_DEPTH)) SMOOTH_LINES_NO_DEPTH else PLAIN_LINES_NO_DEPTH

    private val QUADS_PIPELINE: RenderPipeline by lazy {
        noDepth(RenderPipelines.DEBUG_QUADS, "rendertype_quads_no_depth")
    }

    val QUADS_NO_DEPTH: RenderType by lazy {
        RenderType.create("delicate_quads_no_depth", setup(QUADS_PIPELINE))
    }

    private val SMOOTH_LINES_DEPTH: RenderType by lazy { RenderType.create("delicate_smooth_lines_depth", setup(EspPipelines.LINES_DEPTH)) }
    private val PLAIN_LINES_DEPTH: RenderType by lazy { RenderType.create("delicate_lines_depth", setup(RenderPipelines.LINES_TRANSLUCENT)) }

    val LINES_DEPTH: RenderType
        get() = if (PostPipelines.usable(EspPipelines.LINES_DEPTH)) SMOOTH_LINES_DEPTH else PLAIN_LINES_DEPTH

    val QUADS_DEPTH: RenderType by lazy {
        RenderType.create("delicate_quads_depth", setup(RenderPipelines.DEBUG_QUADS))
    }
}
