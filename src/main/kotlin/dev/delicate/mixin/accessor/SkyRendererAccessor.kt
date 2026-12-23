package dev.delicate.mixin.accessor

import com.mojang.blaze3d.buffers.GpuBuffer
import net.minecraft.client.renderer.SkyRenderer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(SkyRenderer::class)
interface SkyRendererAccessor {
    /** The End sky's cube. An accessor, not reflection, so the release jar's remap renames it along with the field. */
    @Accessor("endSkyBuffer")
    fun delicateEndSkyBuffer(): GpuBuffer
}
