package dev.delicate.mixin.accessor

import net.minecraft.client.sounds.SoundBufferLibrary
import net.minecraft.server.packs.resources.ResourceProvider
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Mutable
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(SoundBufferLibrary::class)
interface SoundBufferLibraryAccessor {
    /** What the sound engine reads every sound file through. */
    @Accessor("resourceManager")
    fun getResourceManager(): ResourceProvider

    @Mutable
    @Accessor("resourceManager")
    fun setResourceManager(provider: ResourceProvider)
}
