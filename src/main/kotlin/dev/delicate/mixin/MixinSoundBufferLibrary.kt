package dev.delicate.mixin

import dev.delicate.mixin.accessor.SoundBufferLibraryAccessor
import dev.delicate.util.SoundFiles
import net.minecraft.client.sounds.SoundBufferLibrary
import net.minecraft.server.packs.resources.ResourceProvider
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(SoundBufferLibrary::class)
abstract class MixinSoundBufferLibrary {
    /** The engine's file reader also opens the user's own sound files, for the ids [SoundFiles] hands out. */
    @Inject(method = ["<init>"], at = [At("TAIL")])
    private fun readUserFiles(
        provider: ResourceProvider,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val library = this as SoundBufferLibraryAccessor
        library.setResourceManager(SoundFiles.provider(library.getResourceManager()))
    }
}
