package dev.delicate.gametest.mixin

import com.llamalad7.mixinextras.injector.ModifyExpressionValue
import net.minecraft.server.MinecraftServer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At

// - Lockstep ties server ticks to client frames
// - Slow software GL keeps the server behind
// - Behind, vanilla skips chunk tasks: spawn never loads
@Mixin(MinecraftServer::class)
abstract class MixinMinecraftServer {
    @ModifyExpressionValue(
        method = ["pollTaskInternal"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;haveTime()Z")],
    )
    private fun alwaysPollChunkTasks(haveTime: Boolean): Boolean = true
}
