package dev.delicate.mixin

import dev.delicate.account.ProxyManager
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.ServerStatusPinger
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.server.network.EventLoopGroupHolder
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import java.net.InetSocketAddress

/**
 * The fallback ping for pre-1.7 servers opens its own socket, bypassing the proxy, so it is skipped while a proxy is in
 * use.
 */
@Mixin(ServerStatusPinger::class)
abstract class MixinServerStatusPinger {
    @Inject(method = ["pingLegacyServer"], at = [At("HEAD")], cancellable = true)
    private fun delicateNoDirectPing(
        address: InetSocketAddress,
        serverAddress: ServerAddress,
        data: ServerData,
        group: EventLoopGroupHolder,
        ci: CallbackInfo,
    ) {
        if (ProxyManager.active != null && address.address?.isLoopbackAddress != true) ci.cancel()
    }
}
