package dev.delicate.render.gpu

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.BlendFactor
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.pipeline.UniformType
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuSampler
import dev.delicate.DelicateMod
import net.minecraft.client.renderer.RenderPassLayouts
import net.minecraft.client.renderer.pipeline.RenderPipelines
import net.minecraft.resources.Identifier
import java.util.Optional

/**
 * Fullscreen post-processing pipelines, built the way vanilla's `PostChain` builds its own so they run on both the
 * Vulkan and OpenGL backends.
 */
object PostPipelines {
    /** Premultiplied colour: lets one pass mix covering colour with additive glow. */
    val BLEND_PREMULTIPLIED = BlendFunction(BlendFactor.ONE, BlendFactor.ONE_MINUS_SRC_ALPHA, BlendFactor.ZERO, BlendFactor.ONE)

    private val SCREEN_TRIANGLE: Identifier = Identifier.withDefaultNamespace("core/screentriangle")

    /** Each pipeline with the pass layout it is drawn in: 26.4 compiles a pipeline for one layout's subpass. */
    private val tracked = LinkedHashMap<RenderPipeline, RenderPassLayout>()
    private val failed = HashSet<Identifier>()

    /** Set once vanilla's shader sources exist; pipelines built later compile on the spot. */
    private var shadersLoaded = false

    /** A fullscreen pipeline over `assets/delicate/shaders/<fragment>.fsh`. */
    fun fullscreen(
        name: String,
        fragment: String,
        samplers: List<String>,
        uniforms: List<String>,
        blend: BlendFunction? = null,
    ): RenderPipeline {
        val layout = BindGroupLayout.builder()
        for (sampler in samplers) layout.withUniform(sampler, UniformType.COMBINED_IMAGE_SAMPLER)
        for (uniform in uniforms) layout.withUniform(uniform, UniformType.UNIFORM_BUFFER)

        val colorTarget =
            if (blend == null) {
                ColorTargetState.DEFAULT
            } else {
                ColorTargetState(Optional.of(blend), ColorTargetState.WRITE_COLOR)
            }

        val pipeline =
            RenderPipeline
                .builder(RenderPipelines.GLOBALS_SNIPPET)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/$name"))
                .withVertexShader(SCREEN_TRIANGLE)
                .withFragmentShader(Identifier.fromNamespaceAndPath("delicate", fragment))
                .withBindGroupLayout(layout.build())
                .withColorTargetState(colorTarget)
                .build()

        return track(pipeline, RenderPassLayouts.COLOR_ONLY)
    }

    /**
     * Adds [pipeline] to the precompiled set; use for any Delicate pipeline. [layout] is the kind of pass it is drawn
     * in: colour and depth in the world, colour only for a fullscreen pass.
     */
    fun track(
        pipeline: RenderPipeline,
        layout: RenderPassLayout = RenderPassLayouts.COLOR_DEPTH,
    ): RenderPipeline {
        tracked[pipeline] = layout
        if (shadersLoaded) compile(pipeline, layout.subpass(0))
        return pipeline
    }

    fun usable(pipeline: RenderPipeline): Boolean = shadersLoaded && pipeline.location !in failed

    /** The compiled form of a [usable] pipeline for [subpass] (by default its own layout's), or null when it did not compile. */
    fun compiled(
        pipeline: RenderPipeline,
        subpass: RenderPassLayout.Subpass = (tracked[pipeline] ?: RenderPassLayouts.COLOR_DEPTH).subpass(0),
    ): CompiledRenderPipeline? {
        if (!usable(pipeline)) return null
        return compile(pipeline, subpass)
    }

    /** `ShaderManager.apply` tail: vanilla has just installed a fresh pipeline cache. */
    fun precompile() {
        shadersLoaded = true
        failed.clear()
        for ((pipeline, layout) in tracked) compile(pipeline, layout.subpass(0))
    }

    private fun compile(
        pipeline: RenderPipeline,
        subpass: RenderPassLayout.Subpass,
    ): CompiledRenderPipeline? {
        val compiled =
            try {
                RenderSystem.getCompiledPipelineNullable(pipeline, subpass)
            } catch (e: Exception) {
                DelicateMod.logger.error("Pipeline {} threw while compiling", pipeline.location, e)
                null
            }

        if (compiled == null && pipeline.location !in failed) {
            failed += pipeline.location
            DelicateMod.logger.error("Pipeline {} failed to compile; effects using it are disabled", pipeline.location)
        }
        return compiled
    }

    fun nearest(): GpuSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)

    /** Runs [pipeline] once over all of [output], or only inside [scissor]: left, top, right, bottom in its pixels. */
    fun draw(
        label: String,
        pipeline: RenderPipeline,
        output: RenderTarget,
        clear: Boolean,
        scissor: IntArray? = null,
        bind: (RenderPass) -> Unit,
    ): Boolean {
        val compiled = compiled(pipeline) ?: return false
        val view = output.getColorTextureView() ?: return false

        val encoder = RenderSystem.getDevice().createCommandEncoder()
        val clearColor = if (clear) Optional.of(ScreenTarget.TRANSPARENT) else Optional.empty()

        encoder.createRenderPass({ label }, RenderPassLayouts.COLOR_ONLY, view, clearColor).use { pass ->
            pass.setPipeline(compiled)
            RenderSystem.bindDefaultUniforms(pass)
            if (scissor != null) {
                val left = scissor[0].coerceIn(0, output.width)
                val right = scissor[2].coerceIn(left, output.width)
                val top = scissor[1].coerceIn(0, output.height)
                val bottom = scissor[3].coerceIn(top, output.height)
                if (right <= left || bottom <= top) return true
                // Blaze3D counts scissor rows from the bottom, as OpenGL does.
                pass.enableScissor(left, output.height - bottom, right - left, bottom - top)
            }
            bind(pass)
            pass.draw(3, 1, 0, 0)
        }
        return true
    }
}
