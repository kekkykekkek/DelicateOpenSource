package dev.delicate.render.gpu

import com.mojang.blaze3d.pipeline.BlendFunction
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.DestFactor
import com.mojang.blaze3d.platform.SourceFactor
import com.mojang.blaze3d.shaders.UniformType
import com.mojang.blaze3d.systems.RenderPass
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import com.mojang.blaze3d.textures.GpuSampler
import com.mojang.blaze3d.textures.GpuTextureView
import dev.delicate.DelicateMod
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import java.util.OptionalInt

/**
 * Fullscreen post-processing pipelines, built the way vanilla's `PostChain` builds its own.
 */
object PostPipelines {
    /** Premultiplied colour: lets one pass mix covering colour with additive glow. */
    val BLEND_PREMULTIPLIED = BlendFunction(SourceFactor.ONE, DestFactor.ONE_MINUS_SRC_ALPHA, SourceFactor.ZERO, DestFactor.ONE)

    private val SCREEN_QUAD: Identifier = Identifier.withDefaultNamespace("core/screenquad")

    private val tracked = LinkedHashSet<RenderPipeline>()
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
        val builder =
            RenderPipeline
                .builder(RenderPipelines.POST_PROCESSING_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/$name"))
                .withVertexShader(SCREEN_QUAD)
                .withFragmentShader(Identifier.fromNamespaceAndPath("delicate", fragment))
        for (sampler in samplers) builder.withSampler(sampler)
        for (uniform in uniforms) builder.withUniform(uniform, UniformType.UNIFORM_BUFFER)
        if (blend == null) builder.withoutBlend() else builder.withBlend(blend).withColorWrite(true, false)
        val pipeline = builder.build()

        return track(pipeline)
    }

    /** Adds [pipeline] to the precompiled set; use for any Delicate pipeline. */
    fun track(pipeline: RenderPipeline): RenderPipeline {
        tracked += pipeline
        if (shadersLoaded) compile(pipeline)
        return pipeline
    }

    fun usable(pipeline: RenderPipeline): Boolean = shadersLoaded && pipeline.location !in failed

    /** The compiled form of a [usable] pipeline, or null when it did not compile. */
    fun compiled(pipeline: RenderPipeline): CompiledRenderPipeline? {
        if (!usable(pipeline)) return null
        return compile(pipeline)
    }

    /** `ShaderManager.apply` tail: vanilla has just installed a fresh pipeline cache. */
    fun precompile() {
        shadersLoaded = true
        failed.clear()
        for (pipeline in tracked) compile(pipeline)
    }

    private fun compile(pipeline: RenderPipeline): CompiledRenderPipeline? {
        val compiled =
            try {
                RenderSystem.getDevice().precompilePipeline(pipeline).takeIf { it.isValid }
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

    fun linear(): GpuSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)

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
        val clearColor = if (clear) OptionalInt.of(0) else OptionalInt.empty()

        encoder.createRenderPass({ label }, view, clearColor).use { pass ->
            pass.setPipeline(pipeline)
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
            pass.draw(0, 3)
        }
        return true
    }
}

/** 26.x's `setUniform(name, view, sampler)` for textures is `bindTexture` in 1.21.11. */
fun RenderPass.setUniform(
    name: String,
    view: GpuTextureView?,
    sampler: GpuSampler?,
) = bindTexture(name, view, sampler)
