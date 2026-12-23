package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.account.ProxyManager
import io.netty.bootstrap.Bootstrap
import io.netty.channel.ChannelFuture
import net.minecraft.network.Connection
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import java.net.InetAddress

@Mixin(Connection::class)
abstract class MixinConnectionProxy {
    private companion object {
        /** Server connections, and the server list's pings, go through the active proxy. */
        @JvmStatic
        @WrapOperation(
            method = ["connect"],
            at = [At(value = "INVOKE", target = "Lio/netty/bootstrap/Bootstrap;connect(Ljava/net/InetAddress;I)Lio/netty/channel/ChannelFuture;", remap = false)],
        )
        private fun delicateProxyConnect(
            bootstrap: Bootstrap,
            address: InetAddress,
            port: Int,
            original: Operation<ChannelFuture>,
        ): ChannelFuture = ProxyManager.connect(bootstrap, address, port) { original.call(bootstrap, address, port) }
    }
}
