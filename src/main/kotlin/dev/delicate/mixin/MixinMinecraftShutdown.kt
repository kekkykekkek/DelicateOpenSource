package dev.delicate.mixin

import dev.delicate.util.BaritoneBridge
import net.minecraft.client.Minecraft
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Stops Baritone's threads at the last step of quitting, just before Main starts its 15-second shutdown watchdog. */
@Mixin(Minecraft::class)
abstract class MixinMinecraftShutdown {
    @Inject(method = ["exitWorldAndClose"], at = [At("TAIL")])
    private fun onExitWorldAndClose(ci: CallbackInfo) {
        BaritoneBridge.stopBackgroundThreads()
    }
}
