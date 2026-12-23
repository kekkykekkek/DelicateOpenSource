package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.util.ConcurrentRead
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.client.multiplayer.PlayerInfo
import net.minecraft.client.player.LocalPlayerResolver
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At

/**
 * Chat heads resolve names on a worker thread while the client thread edits the tab list, so the lookup can throw
 * ConcurrentModificationException. It is retried, then falls through to the online lookup.
 */
@Mixin(LocalPlayerResolver::class)
abstract class MixinLocalPlayerResolver {
    @WrapOperation(
        method = ["fetchByName"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientPacketListener;getPlayerInfoIgnoreCase(Ljava/lang/String;)Lnet/minecraft/client/multiplayer/PlayerInfo;")],
    )
    private fun delicateSafePlayerLookup(
        listener: ClientPacketListener,
        name: String,
        original: Operation<PlayerInfo?>,
    ): PlayerInfo? = ConcurrentRead.retrying(3) { original.call(listener, name) }
}
