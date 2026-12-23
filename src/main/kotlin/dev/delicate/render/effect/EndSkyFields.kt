package dev.delicate.render.effect

import com.mojang.renderpearl.api.buffers.GpuBuffer
import net.minecraft.client.renderer.SkyRenderer
import java.lang.reflect.Field

/**
 * SkyRenderer's End sky cube, read by name for `MixinSkyRenderer`; null when not found. Mixin will not load plain
 * classes from its own package, so it lives here.
 */
object EndSkyFields {
    private val cubeField: Field? = find("endSkyBuffer")

    fun cube(sky: Any): GpuBuffer? = cubeField?.get(sky) as? GpuBuffer

    private fun find(name: String): Field? = runCatching { SkyRenderer::class.java.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
}
