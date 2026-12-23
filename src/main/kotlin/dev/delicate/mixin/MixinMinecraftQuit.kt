package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.misc.AntiQuit
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** AntiQuit: the pause menu's Disconnect button is the only caller of `disconnectFromWorld`. */
@Mixin(Minecraft::class)
abstract class MixinMinecraftQuit {
    @Inject(method = ["disconnectFromWorld"], at = [At("HEAD")], cancellable = true)
    private fun onDisconnectFromWorld(
        message: Component,
        ci: CallbackInfo,
    ) {
        val antiQuit = ModuleManager.get<AntiQuit>() ?: return
        if (antiQuit.guarded { it.intercept(message) } == true) ci.cancel()
    }
}
