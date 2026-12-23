package dev.delicate.render

import com.mojang.blaze3d.ProjectionType
import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.systems.RenderSystem
import dev.delicate.DelicateMod
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.SubmitNodeStorage
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher
import org.joml.Vector4f
import java.lang.reflect.Field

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

    /**
     * Built Skybox's sky-over-shaders pipeline in 26.x. On 1.21.11 the sky is not repainted over a shader pack's
     * frame (the pack's own sky shows), so there is nothing to build.
     */
    fun init() {}

    /**
     * `LevelRenderer.render` head: notes whether a pack is on, and the projection, [terrainFog] and [fogColor] to draw
     * our visuals with afterwards.
     */
    fun beginLevel(
        terrainFog: GpuBufferSlice,
        fogColor: Vector4f,
    ) {
        // A frame that never reached its tail must not have its leftovers drawn with the next one.
        if (hasSubmits) runCatching { storage.clear() }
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
    fun context(ctx: WorldRenderContext): WorldRenderContext = if (active) DeferredContext(ctx) else ctx

    private class DeferredContext(
        private val base: WorldRenderContext,
    ) : WorldRenderContext by base {
        override fun commandQueue(): SubmitNodeCollector = collector(base.commandQueue())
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
        val drawSubmits = hasSubmits
        if (!drawSubmits) return
        hasSubmits = false
        val modelView = RenderSystem.getModelViewStack()
        val savedFog = RenderSystem.getShaderFog()
        RenderSystem.backupProjectionMatrix()
        modelView.pushMatrix().mul(CameraState.viewMatrix)
        try {
            projection?.let { RenderSystem.setProjectionMatrix(it, projectionType) }
            fog?.let { RenderSystem.setShaderFog(it) }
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
        val bufferSource = Minecraft.getInstance().renderBuffers().bufferSource()
        featureDispatcher().renderAllFeatures()
        bufferSource.endBatch()
    }

    /** A dispatcher of our own, because vanilla's frame is closed by the time ours is drawn. */
    private fun featureDispatcher(): FeatureRenderDispatcher {
        dispatcher?.let { return it }
        val mc = Minecraft.getInstance()
        val buffers = mc.renderBuffers()
        return FeatureRenderDispatcher(
            storage,
            mc.blockRenderer,
            buffers.bufferSource(),
            mc.atlasManager,
            buffers.outlineBufferSource(),
            buffers.crumblingBufferSource(),
            mc.font,
        ).also { dispatcher = it }
    }
}
