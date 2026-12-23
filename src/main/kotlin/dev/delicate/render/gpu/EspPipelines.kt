package dev.delicate.render.gpu

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.shaders.UniformType
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier

/** Vanilla's line and fill pipelines with anti-aliased lines, plus fading variants for geometry kept on the GPU. */
object EspPipelines {
    private val LINES_SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/esp_lines")
    private val FILL_SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/esp_fill")

    /** Always passes and never writes, so the geometry lands on top of the world. */
    val NO_DEPTH = DepthState.NO_DEPTH

    private val LINES: RenderPipeline get() = RenderPipelines.LINES_TRANSLUCENT

    /** [source]'s uniforms, blending, vertex format and mode around our [shader]. */
    private fun derive(
        source: RenderPipeline,
        name: String,
        shader: Identifier,
        depth: DepthState?,
        fade: Boolean,
    ): RenderPipeline {
        val builder =
            RenderPipeline
                .builder()
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/$name"))
                .withVertexShader(shader)
                .withFragmentShader(shader)
                .copyFrom(source)
        if (fade) builder.withUniform("EspFade", UniformType.UNIFORM_BUFFER).withShaderDefine("FADE")
        builder.withDepth(depth ?: DepthState.of(source))
        return PostPipelines.track(builder.build())
    }

    val LINES_NO_DEPTH: RenderPipeline by lazy { derive(LINES, "esp_lines_no_depth", LINES_SHADER, NO_DEPTH, false) }
    val LINES_DEPTH: RenderPipeline by lazy { derive(LINES, "esp_lines_depth", LINES_SHADER, DepthState.of(LINES), false) }

    val FADE_LINES_NO_DEPTH: RenderPipeline by lazy { derive(LINES, "esp_lines_fade_no_depth", LINES_SHADER, NO_DEPTH, true) }
    val FADE_LINES_DEPTH: RenderPipeline by lazy { derive(LINES, "esp_lines_fade_depth", LINES_SHADER, DepthState.of(LINES), true) }
    val FADE_FILL_NO_DEPTH: RenderPipeline by lazy { derive(RenderPipelines.DEBUG_QUADS, "esp_fill_fade_no_depth", FILL_SHADER, NO_DEPTH, true) }
    val FADE_FILL_DEPTH: RenderPipeline by lazy {
        derive(RenderPipelines.DEBUG_QUADS, "esp_fill_fade_depth", FILL_SHADER, DepthState.of(RenderPipelines.DEBUG_QUADS), true)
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
