package dev.delicate.util

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuSampler
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.ExternalTextureProvider
import net.minecraft.client.renderer.texture.TextureHandle
import net.minecraft.client.renderer.texture.TextureResources
import net.minecraft.resources.Identifier

/**
 * A picture uploaded to the GPU through [TextureResources]. [register] lists it with the texture manager under an id,
 * so render types and skins can name it; [close] removes and frees it.
 */
class UploadedTexture private constructor(
    private val resources: TextureResources,
) : TextureHandle by resources,
    AutoCloseable {
    private var registeredAs: Identifier? = null

    /** Lists this texture under [id], in place of whatever was there. */
    fun register(id: Identifier): UploadedTexture {
        Minecraft.getInstance().textureManager.registerProvider(id, ExternalTextureProvider(resources))
        registeredAs = id
        return this
    }

    override fun close() {
        // The texture manager's entry only points at this texture, so releasing it frees nothing of ours.
        registeredAs?.let { Minecraft.getInstance().textureManager.release(it) }
        registeredAs = null
        resources.close()
    }

    companion object {
        /** Uploads [image] and frees it, as DynamicTexture took ownership of its image. */
        fun of(
            label: String,
            image: NativeImage,
            sampler: GpuSampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST),
        ): UploadedTexture = image.use { UploadedTexture(TextureResources.from2dImage({ label }, it, sampler)) }
    }
}
