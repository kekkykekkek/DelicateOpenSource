package dev.delicate.mixin.accessor

import net.minecraft.client.multiplayer.resolver.AddressCheck
import net.minecraft.client.multiplayer.resolver.ServerNameResolver
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(ServerNameResolver::class)
interface ServerNameResolverAccessor {
    /** Mojang's server blocklist, which a lookup through the proxy checks just as vanilla's does. */
    @Accessor("addressCheck")
    fun delicateAddressCheck(): AddressCheck
}
