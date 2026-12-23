package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.misc.CustomSounds
import dev.delicate.module.modules.misc.SoundBlocker
import dev.delicate.module.modules.render.SoundESP
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundEngine
import net.minecraft.client.sounds.SoundManager
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** SoundBlocker, SoundESP and CustomSounds: every sound the client plays passes one of these two doors. */
@Mixin(SoundManager::class)
abstract class MixinSoundManager {
    @Inject(method = ["play"], at = [At("HEAD")], cancellable = true)
    private fun onPlay(
        sound: SoundInstance,
        cir: CallbackInfoReturnable<SoundEngine.PlayResult>,
    ) {
        // Marked even when muted: the sound still happened where it did.
        ModuleManager.get<SoundESP>()?.guarded { it.onSound(sound) }
        if (ModuleManager.get<SoundBlocker>()?.guarded { it.mutes(sound) } == true ||
            ModuleManager.get<CustomSounds>()?.guarded { it.replaces(sound) } == true
        ) {
            cir.returnValue = SoundEngine.PlayResult.NOT_STARTED
        }
    }

    @Inject(method = ["playDelayed"], at = [At("HEAD")], cancellable = true)
    private fun onPlayDelayed(
        sound: SoundInstance,
        delay: Int,
        ci: CallbackInfo,
    ) {
        if (ModuleManager.get<SoundBlocker>()?.guarded { it.mutes(sound) } == true) ci.cancel()
    }
}
