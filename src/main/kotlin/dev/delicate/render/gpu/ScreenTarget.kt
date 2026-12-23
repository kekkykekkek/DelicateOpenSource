package dev.delicate.render.gpu

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import net.minecraft.client.Minecraft
import org.joml.Vector4f
import org.joml.Vector4fc

/** An offscreen colour target that follows the main render target's size, divided by [divisor]. */
class ScreenTarget(
    private val label: String,
    private val useDepth: Boolean = false,
    private val divisor: Int = 1,
) {
    private var target: RenderTarget? = null

    /** The target at the current size. Render thread only. */
    fun ensure(): RenderTarget {
        RenderSystem.assertOnRenderThread()

        val main = Minecraft.getInstance().gameRenderer.mainRenderTarget()
        val width = (main.width / divisor).coerceAtLeast(1)
        val height = (main.height / divisor).coerceAtLeast(1)

        val existing = target
        if (existing == null) {
            // D32 matches the main target, which is what a depth copy from it would need.
            val depthFormat = if (useDepth) GpuFormat.D32_FLOAT else null
            return TextureTarget(label, width, height, GpuFormat.RGBA8_UNORM, depthFormat).also { target = it }
        }

        if (existing.width != width || existing.height != height) existing.resize(width, height)
        return existing
    }

    /** Clears colour to transparent and depth to the reverse-Z far plane. */
    fun clear() {
        val current = ensure()
        val color = current.getColorTexture() ?: return
        val encoder = RenderSystem.getDevice().createCommandEncoder()

        val depth = current.getDepthTexture()
        if (depth != null) {
            encoder.clearColorAndDepthTextures(color, TRANSPARENT, depth, 0.0)
        } else {
            encoder.clearColorTexture(color, TRANSPARENT)
        }
    }

    fun close() {
        target?.destroyBuffers()
        target = null
    }

    companion object {
        val TRANSPARENT: Vector4fc = Vector4f(0f, 0f, 0f, 0f)
    }
}
