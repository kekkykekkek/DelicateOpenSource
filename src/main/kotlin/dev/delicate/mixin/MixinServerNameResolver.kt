package dev.delicate.mixin

import dev.delicate.account.ProxyDns
import dev.delicate.account.ProxyManager
import dev.delicate.mixin.accessor.ServerNameResolverAccessor
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.client.multiplayer.resolver.ServerNameResolver
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable
import java.util.Optional

/** Joining and the server list: with a proxy in use, a server's name is looked up through it rather than from this machine. */
@Mixin(ServerNameResolver::class)
abstract class MixinServerNameResolver {
    @Inject(method = ["resolveAddress"], at = [At("HEAD")], cancellable = true)
    private fun delicateResolveThroughProxy(
        address: ServerAddress,
        cir: CallbackInfoReturnable<Optional<ResolvedServerAddress>>,
    ) {
        val proxy = ProxyManager.proxyFor(address.host) ?: return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val check = (this as ServerNameResolverAccessor).delicateAddressCheck()
        cir.returnValue = ProxyDns.resolve(proxy, address, check)
    }
}
