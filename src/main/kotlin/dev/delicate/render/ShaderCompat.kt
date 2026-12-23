package dev.delicate.render

import com.mojang.blaze3d.ProjectionType
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.Skybox
import dev.delicate.render.gpu.PostPipelines
import dev.delicate.render.gpu.ScreenTarget
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelSubmitContext
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.RenderPassLayouts
import net.minecraft.client.renderer.SkyRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.SubmitNodeStorage
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher
import net.minecraft.world.level.dimension.DimensionType
import org.joml.Vector4f
import java.lang.reflect.Field
import java.util.Optional
import java.util.OptionalDouble

/**
 * Iris shader pack support. While a pack is on, its later passes paint over anything it does not know, so Delicate's
 * world visuals are collected here and drawn over the finished frame. The depth buffer is still vanilla's by then.
 */
object ShaderCompat {
    /** Iris's `isShaderPackInUse`, or null without Iris, which is optional and so found by name. */
    private val packInUse: (() -> Boolean)? by lazy {
        runCatching {
            val api = Class.forName("net.irisshaders.iris.api.v0.IrisApi")
            val instance = api.getMethod("getInstance").invoke(null)
            val isShaderPackInUse = api.getMethod("isShaderPackInUse")
            val check: () -> Boolean = { isShaderPackInUse.invoke(instance) as Boolean }
            check
        }.getOrNull()
    }

    /**
     * Iris's hand renderer and the flag it filters held items by. Outside its two hand passes Iris cancels every arm
     * and item, so a capture there would come out empty. Looked up on first use because loading the class needs the
     * render device.
     */
    private val irisHands: Pair<Any, Field>? by lazy {
        runCatching {
            val type = Class.forName("net.irisshaders.iris.pathways.HandRenderer")
            type.getField("INSTANCE").get(null) to type.getDeclaredField("renderingSolid").apply { isAccessible = true }
        }.getOrNull()
    }

    /** Whether a shader pack is drawing this frame's level; read at the start of each level render. */
    var active = false
        private set

    private val storage = SubmitNodeStorage()
    private var dispatcher: FeatureRenderDispatcher? = null
    private var hasSubmits = false

    private var projection: GpuBufferSlice? = null
    private var projectionType = ProjectionType.PERSPECTIVE
    private var fog: GpuBufferSlice? = null

    /** The frame's clear colour, which vanilla shows wherever its sky leaves a gap (low on the horizon). */
    private val clearColor = Vector4f()

    private val skyTarget = ScreenTarget("Delicate sky over shaders")
    private var sky: SkyRenderer? = null

    /** Lays [skyTarget] over the pack's frame wherever the depth is still at the far plane. */
    private val SKY_OVER: RenderPipeline by lazy {
        PostPipelines.fullscreen("sky_over_shaders", "post/sky_over_shaders", listOf("SkySampler", "DepthSampler"), emptyList())
    }

    /** Builds the sky pipeline with the others, so it is compiled before the first frame needs it. */
    fun init() {
        SKY_OVER
    }

    /**
     * `LevelRenderer.render` head: notes whether a pack is on, and the projection, [terrainFog] and [fogColor] to draw
     * our visuals with afterwards.
     */
    fun beginLevel(
        terrainFog: GpuBufferSlice,
        fogColor: Vector4f,
    ) {
        // A frame that never reached its tail must not have its leftovers drawn with the next one.
        if (hasSubmits) {
            val _ = runCatching { featureDispatcher().prepareFrame(storage).close() }
        }
        hasSubmits = false
        active = packInUse?.let { runCatching { it() }.getOrDefault(false) } ?: false
        if (!active) return
        projection = RenderSystem.getProjectionMatrixBuffer()
        projectionType = RenderSystem.getProjectionType()
        fog = terrainFog
        clearColor.set(fogColor.x, fogColor.y, fogColor.z, 1f)
    }

    /** Where this frame's world visuals go: vanilla's [frame] collector normally, ours under a shader pack. */
    fun collector(frame: SubmitNodeCollector): SubmitNodeCollector {
        if (!active) return frame
        hasSubmits = true
        return storage
    }

    /** [ctx] with its collector swapped for ours while a shader pack is on. */
    fun context(ctx: LevelSubmitContext): LevelSubmitContext = if (active) DeferredContext(ctx) else ctx

    private class DeferredContext(
        private val base: LevelSubmitContext,
    ) : LevelSubmitContext by base {
        override fun submitNodeCollector(): SubmitNodeCollector = collector(base.submitNodeCollector())
    }

    /**
     * Runs a hand [submit] so every arm and item gets through under a shader pack: once as Iris's solid hand pass and
     * once as its translucent one.
     */
    fun allHands(submit: () -> Unit) {
        if (!active) return submit()
        val (hands, solid) = irisHands ?: return submit()
        val was = solid.getBoolean(hands)
        try {
            solid.setBoolean(hands, true)
            submit()
            solid.setBoolean(hands, false)
            submit()
        } finally {
            solid.setBoolean(hands, was)
        }
    }

    /** `LevelRenderer.render` tail, after the pack's final pass: Skybox's sky, then everything collected this frame. */
    fun flush() {
        if (!active) return
        val paintSky = ModuleManager.get<Skybox>()?.guarded { it.paintsOverShaders() } == true
        val drawSubmits = hasSubmits
        if (!paintSky && !drawSubmits) return
        hasSubmits = false
        val modelView = RenderSystem.getModelViewStack()
        val savedFog = RenderSystem.getShaderFog()
        RenderSystem.backupProjectionMatrix()
        modelView.pushMatrix().mul(CameraState.viewMatrix)
        try {
            projection?.let { RenderSystem.setProjectionMatrix(it, projectionType) }
            fog?.let { RenderSystem.setShaderFog(it) }
            if (paintSky) paintSky()
            if (drawSubmits) drawSubmits()
        } catch (t: Throwable) {
            DelicateMod.logger.error("Drawing over the shader pack failed", t)
        } finally {
            modelView.popMatrix()
            RenderSystem.restoreProjectionMatrix()
            savedFog?.let { RenderSystem.setShaderFog(it) }
        }
    }

    private fun drawSubmits() {
        val main = Minecraft.getInstance().gameRenderer.mainRenderTarget()
        val color = main.getColorTextureView()
        val depth = main.getDepthTextureView()
        featureDispatcher().prepareFrame(storage).use { frame ->
            if (color == null || depth == null || frame.isEmpty()) return
            RenderSystem
                .getDevice()
                .createCommandEncoder()
                .createRenderPass({ "Delicate over shaders" }, RenderPassLayouts.COLOR_DEPTH, color, Optional.empty(), depth, OptionalDouble.empty())
                .use { pass ->
                    RenderSystem.bindDefaultUniforms(pass)
                    frame.executeSolid(pass)
                    frame.executeTranslucent(pass)
                    frame.executeSeeThrough(pass)
                    frame.executeAlwaysOnTop(pass)
                }
        }
    }

    /**
     * Draws this frame's sky with a sky renderer of our own into [skyTarget], then lays it over the pack's sky pixels.
     */
    private fun paintSky() {
        val mc = Minecraft.getInstance()
        val levelState = mc.gameRenderer.gameRenderState().levelRenderState
        val state = levelState.skyRenderState
        if (fog == null) return
        if (state.skybox == DimensionType.Skybox.NONE) return
        val main = mc.gameRenderer.mainRenderTarget()
        val depth = main.getDepthTextureView() ?: return

        val target = skyTarget.ensure()
        val drawn = target.getColorTextureView() ?: return
        if (levelState.shouldResetSkyRenderer || sky == null) {
            sky?.close()
            sky = SkyRenderer(mc.textureManager, mc.atlasManager)
        }
        val renderer = sky ?: return
        renderer.prepare(state)
        // As vanilla's own sky pass: cleared to the fog colour, then the sky over it, with the fog [flush] set.
        RenderSystem
            .getDevice()
            .createCommandEncoder()
            .createRenderPass({ "Delicate sky over shaders" }, RenderPassLayouts.COLOR_ONLY, drawn, Optional.of(clearColor))
            .use { pass ->
                RenderSystem.bindDefaultUniforms(pass)
                renderer.render(state, pass, clearColor)
            }
        PostPipelines.draw("Delicate sky over shaders", SKY_OVER, main, clear = false) { pass ->
            pass.setUniform("SkySampler", drawn, PostPipelines.nearest())
            pass.setUniform("DepthSampler", depth, PostPipelines.nearest())
        }
    }

    /** A dispatcher of our own, because vanilla's frame is closed by the time ours is drawn. */
    private fun featureDispatcher(): FeatureRenderDispatcher {
        dispatcher?.let { return it }
        val mc = Minecraft.getInstance()
        val gameRenderer = mc.gameRenderer
        return FeatureRenderDispatcher(
            gameRenderer.renderBuffers(),
            mc.modelManager,
            mc.atlasManager,
            mc.font,
            gameRenderer.gameRenderState(),
        ).also { dispatcher = it }
    }
}
