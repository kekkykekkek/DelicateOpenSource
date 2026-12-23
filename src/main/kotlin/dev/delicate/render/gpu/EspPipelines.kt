package dev.delicate.render.gpu

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.CompareOp
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.UniformType
import net.minecraft.client.renderer.pipeline.RenderPipelines
import net.minecraft.client.renderer.pipeline.variant.DebugPrimitiveRenderPipelineVariant
import net.minecraft.client.renderer.pipeline.variant.LineRenderPipelineVariant
import net.minecraft.resources.Identifier

/** Vanilla's line and fill pipelines with anti-aliased lines, plus fading variants for geometry kept on the GPU. */
object EspPipelines {
    private val LINES_SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/esp_lines")
    private val FILL_SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/esp_fill")

    /** Always passes and never writes, so the geometry lands on top of the world. */
    val NO_DEPTH = DepthStencilState(CompareOp.ALWAYS_PASS, false)

    private val FADE_LAYOUT: BindGroupLayout = BindGroupLayout.builder().withUniform("EspFade", UniformType.UNIFORM_BUFFER).build()

    /** Vanilla's translucent lines without depth writes, the form drawn outside improved transparency. */
    val VANILLA_LINES: RenderPipeline by lazy {
        RenderPipelines.lines(RenderPipelines.LinesParameters(LineRenderPipelineVariant.TRANSLUCENT_NO_DEPTH_WRITE, null))
    }

    /** Vanilla's debug quads, the form drawn outside improved transparency. */
    val VANILLA_QUADS: RenderPipeline by lazy {
        RenderPipelines.debugPrimitive(RenderPipelines.DebugPrimitiveParameters(DebugPrimitiveRenderPipelineVariant.QUADS, null))
    }

    private val LINES: RenderPipeline get() = VANILLA_LINES

    /**
     * [source]'s layouts, blending, vertex format and topology around our [shader]. The pipeline constructor is
     * protected, so the copy goes through the builder.
     */
    private fun derive(
        source: RenderPipeline,
        name: String,
        shader: Identifier,
        depth: DepthStencilState?,
        fade: Boolean,
    ): RenderPipeline {
        val builder =
            RenderPipeline
                .builder()
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/$name"))
                .withVertexShader(shader)
                .withFragmentShader(shader)
                .withVertexBinding(0, source.getVertexFormatBinding(0)!!)
                .withPrimitiveTopology(source.primitiveTopology)
                .withCull(source.isCull)
        // The target states are typed nullable; vanilla's lines and quads always set the first.
        source.colorTargetStates.firstOrNull()?.let { builder.withColorTargetState(it) }
        for (layout in source.bindGroupLayouts) builder.withBindGroupLayout(layout)
        if (fade) builder.withBindGroupLayout(FADE_LAYOUT).withShaderDefine("FADE")
        if (depth != null) builder.withDepthStencilState(depth)
        return PostPipelines.track(builder.build())
    }

    // There is no plain LINES pipeline; the translucent lines without depth writes are the base for both.
    val LINES_NO_DEPTH: RenderPipeline by lazy { derive(LINES, "esp_lines_no_depth", LINES_SHADER, NO_DEPTH, false) }
    val LINES_DEPTH: RenderPipeline by lazy { derive(LINES, "esp_lines_depth", LINES_SHADER, LINES.depthStencilState, false) }

    val FADE_LINES_NO_DEPTH: RenderPipeline by lazy { derive(LINES, "esp_lines_fade_no_depth", LINES_SHADER, NO_DEPTH, true) }
    val FADE_LINES_DEPTH: RenderPipeline by lazy { derive(LINES, "esp_lines_fade_depth", LINES_SHADER, LINES.depthStencilState, true) }
    val FADE_FILL_NO_DEPTH: RenderPipeline by lazy { derive(VANILLA_QUADS, "esp_fill_fade_no_depth", FILL_SHADER, NO_DEPTH, true) }
    val FADE_FILL_DEPTH: RenderPipeline by lazy {
        derive(VANILLA_QUADS, "esp_fill_fade_depth", FILL_SHADER, VANILLA_QUADS.depthStencilState, true)
    }

    /** Builds them all now, so the shader manager precompiles them with vanilla's. */
    fun init() {
        LINES_NO_DEPTH
        LINES_DEPTH
        FADE_LINES_NO_DEPTH
        FADE_LINES_DEPTH
        FADE_FILL_NO_DEPTH
        FADE_FILL_DEPTH
    }
}
